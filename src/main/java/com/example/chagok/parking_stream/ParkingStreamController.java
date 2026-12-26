package com.example.chagok.parking_stream;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.config.jwt.LoginUser;

@RestController
public class ParkingStreamController {
    private final ParkingStreamService streams;

    public ParkingStreamController(ParkingStreamService streams) {
        this.streams = streams;
    }

    @GetMapping(value = "/api/parking/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> subscribe(
            @AuthenticationPrincipal LoginUser user, @RequestParam("branchId") Long branchId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no").body(streams.subscribe(user, branchId));
    }
}
