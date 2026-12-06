package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.request.StartLiveLocationRequest;
import org.dr.dto.request.UpdateLiveLocationRequest;
import org.dr.dto.response.LiveLocationResponse;
import org.dr.model.User;
import org.dr.service.LiveLocationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/conversations/{conversationId}/live-locations")
@CrossOrigin("*")
@RequiredArgsConstructor
public class LiveLocationController {

    private final LiveLocationService liveLocationService;

    @PostMapping
    public ResponseEntity<LiveLocationResponse> startLiveLocation(
            @PathVariable String conversationId,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody StartLiveLocationRequest request) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        LiveLocationResponse response = liveLocationService.startLiveLocation(conversationId, user.getId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    public ResponseEntity<List<LiveLocationResponse>> getActiveLiveLocations(
            @PathVariable String conversationId,
            @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(liveLocationService.getActiveLiveLocations(conversationId, user.getId()));
    }

    @PatchMapping("/{sessionId}")
    public ResponseEntity<LiveLocationResponse> updateLiveLocation(
            @PathVariable String conversationId,
            @PathVariable String sessionId,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody UpdateLiveLocationRequest request) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(
                liveLocationService.updateLiveLocation(conversationId, sessionId, user.getId(), request));
    }

    @PostMapping("/{sessionId}/stop")
    public ResponseEntity<LiveLocationResponse> stopLiveLocation(
            @PathVariable String conversationId,
            @PathVariable String sessionId,
            @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(liveLocationService.stopLiveLocation(conversationId, sessionId, user.getId()));
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<LiveLocationResponse> deleteLiveLocation(
            @PathVariable String conversationId,
            @PathVariable String sessionId,
            @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(liveLocationService.stopLiveLocation(conversationId, sessionId, user.getId()));
    }
}
