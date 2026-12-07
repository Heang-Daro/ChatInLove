package org.dr.controller;

import lombok.RequiredArgsConstructor;
import org.dr.dto.response.SharedProfileResponse;
import org.dr.service.SharedProfileService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Unauthenticated public endpoints for deep-linked profile previews.
 * Strictly returns non-sensitive profile data and remains protected by `/api/**` rate limiting.
 */
@RestController
@RequestMapping("/api/public/profiles")
@CrossOrigin("*")
@RequiredArgsConstructor
public class PublicProfileController {

    private final SharedProfileService sharedProfileService;

    @GetMapping("/shared/{shareToken}")
    public ResponseEntity<SharedProfileResponse> getSharedProfile(@PathVariable String shareToken) {
        return ResponseEntity.ok(sharedProfileService.getSharedProfile(shareToken));
    }
}
