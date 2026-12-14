package com.example.chagok.Parking_record.controller;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.chagok.Parking_record.service.VehicleMatchService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class VehicleMatchAnalyzeTest {
    private static final String ANALYZE_PATH = "/api/vehicle-match/analyze";
    private static final MockMultipartFile PLATE_VIDEO = new MockMultipartFile(
            "plateVideo", "plate.mp4", "video/mp4", new byte[] {0, 8, (byte) 0xff});
    private static final MockMultipartFile PARKING_VIDEO = new MockMultipartFile(
            "parkingVideo", "parking.mp4", "video/mp4", new byte[] {0, 9, (byte) 0xfe});
    private static final String SCAN_JSON = """
            {"scan_results":[{"plate":"12가3456","confidence":0.9876543210123456789}],"frame_count":14}
            """;
    private static final String PARKING_JSON = """
            {
              "matches":[{"vehicle_id":1,"plate":"12가3456"}],
              "vehicles":[
                {"id":1,"status":"matched"},
                {"id":2,"error":"analysis failed"},
                {"id":3,"status":"unmatched","plate":null}
              ],
              "remaining_plates":["78나9012"],
              "extra":{"frames":[1,18],"complete":true}
            }
            """;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final Queue<PythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private HttpServer pythonServer;

    @AfterEach
    void stopPython() {
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
    }

    @Test
    void sendsBothVideosInOrderWithOneSessionAndReturnsTheFullJson() throws Exception {
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(200, PARKING_JSON));

        byte[] responseBody = mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsByteArray();

        var jsonReader = jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        JsonNode response = jsonReader.readTree(responseBody);
        JsonNode result = response.get("result");
        String sessionId = result.get("session_id").asString();
        assertThat(UUID.fromString(sessionId).toString()).isEqualTo(sessionId);
        assertThat(response.size()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.get("scan")).isEqualTo(jsonReader.readTree(SCAN_JSON));
        assertThat(result.get("parking")).isEqualTo(jsonReader.readTree(PARKING_JSON));

        assertThat(pythonRequests).hasSize(2);
        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + sessionId + "/scan", "step=1", PLATE_VIDEO);
        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + sessionId + "/parking", null, PARKING_VIDEO);
    }

    @Test
    void returnsTheExactScanErrorAndDoesNotSendTheParkingVideo() throws Exception {
        String error = "{ \"detail\":\"번호판을 처리할 수 없습니다\" }\n";
        MockMvc mvc = startPython(new PythonResponse(422, error), new PythonResponse(200, PARKING_JSON));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().is(422))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().bytes(error.getBytes(UTF_8)));

        assertThat(pythonRequests).hasSize(1);
        assertThat(pythonRequests.remove().uri().getPath()).endsWith("/scan");
    }

    @Test
    void returnsTheExactParkingError() throws Exception {
        String error = "{\"detail\":[\"parking analysis unavailable\"]}\n";
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(503, error));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().bytes(error.getBytes(UTF_8)));

        assertThat(pythonRequests).hasSize(2);
    }

    @Test
    void rejectsMissingAndEmptyVideosBeforeCallingPython() throws Exception {
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(200, PARKING_JSON));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO)).andExpect(status().isBadRequest());
        mvc.perform(multipart(ANALYZE_PATH).file(PARKING_VIDEO)).andExpect(status().isBadRequest());
        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO)
                .file(new MockMultipartFile("parkingVideo", "empty.mp4", "video/mp4", new byte[0])))
                .andExpect(status().isBadRequest());

        assertThat(pythonRequests).isEmpty();
    }

    private MockMvc startPython(PythonResponse scanResponse, PythonResponse parkingResponse) throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.createContext("/vehicle-match/", exchange -> {
            try (exchange) {
                URI requestUri = exchange.getRequestURI();
                pythonRequests.add(new PythonRequest(exchange.getRequestMethod(), requestUri,
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        new String(exchange.getRequestBody().readAllBytes(), ISO_8859_1)));
                sendJson(exchange, requestUri.getPath().endsWith("/scan") ? scanResponse : parkingResponse);
            }
        });
        pythonServer.start();

        String baseUrl = "http://127.0.0.1:" + pythonServer.getAddress().getPort();
        VehicleMatchService service = new VehicleMatchService(baseUrl, "PT5S", jsonMapper);
        return MockMvcBuilders.standaloneSetup(new VehicleMatchController(service)).build();
    }

    private static void sendJson(HttpExchange exchange, PythonResponse response) throws IOException {
        byte[] body = response.body().getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(response.status(), body.length);
        exchange.getResponseBody().write(body);
    }

    private static void assertVideoRequest(
            PythonRequest request, String path, String query, MockMultipartFile video) throws IOException {
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath()).isEqualTo(path);
        assertThat(request.uri().getQuery()).isEqualTo(query);
        MediaType contentType = MediaType.parseMediaType(request.contentType());
        assertThat(contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
        assertThat(contentType.getParameter("boundary")).isNotBlank();
        assertThat(request.body())
                .contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + video.getOriginalFilename() + "\"")
                .contains("\r\n\r\n" + new String(video.getBytes(), ISO_8859_1) + "\r\n");
    }

    private record PythonRequest(String method, URI uri, String contentType, String body) {}

    private record PythonResponse(int status, String body) {}
}
