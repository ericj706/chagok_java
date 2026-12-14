package com.example.chagok.Parking_record.service;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriBuilder;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Service
public class VehicleMatchService {
    private final RestClient vehicleMatchApi;
    private final ObjectReader jsonReader;

    public VehicleMatchService(
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.vehicle-match-api.read-timeout:PT45M}") String readTimeout,
            JsonMapper jsonMapper) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.parse(readTimeout));
        vehicleMatchApi = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        jsonReader = jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    public ResponseEntity<?> analyze(MultipartFile plateVideo, MultipartFile parkingVideo) {
        if (plateVideo.isEmpty() || parkingVideo.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "번호판 영상과 주차 영상이 모두 필요합니다.");
        }

        String sessionId = UUID.randomUUID().toString();
        ResponseEntity<byte[]> scan = scan(sessionId, plateVideo, 1);
        if (!scan.getStatusCode().isSameCodeAs(HttpStatus.OK)) {
            return scan;
        }

        ResponseEntity<byte[]> parking = matchParking(sessionId, parkingVideo);
        if (!parking.getStatusCode().isSameCodeAs(HttpStatus.OK)) {
            return parking;
        }

        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(Map.of("result", Map.of(
                "session_id", sessionId,
                "scan", readJsonObject(scan.getBody()),
                "parking", readJsonObject(parking.getBody()))));
    }

    private JsonNode readJsonObject(byte[] body) {
        try {
            JsonNode json = body == null ? null : jsonReader.readTree(body);
            if (json != null && json.isObject()) {
                return json;
            }
        } catch (JacksonException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "차량 매칭 서버의 응답 형식이 올바르지 않습니다.", exception);
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "차량 매칭 서버의 응답 형식이 올바르지 않습니다.");
    }

    public ResponseEntity<byte[]> scan(String sessionId, MultipartFile file, int step) {
        return sendVideo(file, uri -> uri.path("/vehicle-match/{sessionId}/scan")
                .queryParam("step", step)
                .build(sessionId));
    }

    public ResponseEntity<byte[]> matchParking(String sessionId, MultipartFile file) {
        return sendVideo(file, uri -> uri.path("/vehicle-match/{sessionId}/parking").build(sessionId));
    }

    private ResponseEntity<byte[]> sendVideo(MultipartFile file, Function<UriBuilder, URI> endpoint) {
        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("file", file.getResource());

        try {
            return vehicleMatchApi.post()
                    .uri(endpoint)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(multipart)
                    .exchange((request, response) -> {
                        var result = ResponseEntity.status(response.getStatusCode());
                        MediaType contentType = response.getHeaders().getContentType();
                        if (contentType != null) {
                            result.contentType(contentType);
                        }
                        return result.body(response.getBody().readAllBytes());
                    });
        } catch (ResourceAccessException exception) {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                throw new ResponseStatusException(
                        HttpStatus.GATEWAY_TIMEOUT, "차량 매칭 서버 응답 시간이 초과됐습니다.", exception);
            }
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "차량 매칭 서버에 연결할 수 없습니다.", exception);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "차량 매칭 서버의 응답을 처리할 수 없습니다.", exception);
        }
    }
}
