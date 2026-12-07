package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.request.UploadE2eeKeyBundleRequest;
import org.dr.dto.response.E2eeKeyBundleResponse;
import org.dr.model.User;
import org.dr.service.E2eeKeyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/e2ee/keys")
@CrossOrigin("*")
@RequiredArgsConstructor
public class E2eeKeyController {

    private final E2eeKeyService e2eeKeyService;

    @RequestMapping(value = "/me", method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<E2eeKeyBundleResponse> uploadMyKeys(
            @AuthenticationPrincipal User principal,
            @Valid @RequestBody UploadE2eeKeyBundleRequest request) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(e2eeKeyService.uploadMyKeys(principal.getId(), request));
    }

    @GetMapping("/me/prekeys-count")
    public ResponseEntity<Map<String, Long>> getMyPreKeysCount(@AuthenticationPrincipal User principal) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(Map.of("count", e2eeKeyService.countRemainingPreKeys(principal.getId())));
    }

    @GetMapping("/{userId}")
    public ResponseEntity<E2eeKeyBundleResponse> getUserKeyBundle(
            @AuthenticationPrincipal User principal,
            @PathVariable String userId) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(e2eeKeyService.getKeyBundleForUser(userId));
    }

    @PostMapping("/batch")
    public ResponseEntity<List<E2eeKeyBundleResponse>> getBatchKeyBundles(
            @AuthenticationPrincipal User principal,
            @RequestBody Map<String, List<String>> body) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        List<String> userIds = body != null ? body.get("userIds") : List.of();
        return ResponseEntity.ok(e2eeKeyService.getKeyBundlesBatch(userIds));
    }
}
