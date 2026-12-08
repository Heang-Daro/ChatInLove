package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.request.BlockIpRequest;
import org.dr.dto.request.PurgeSpamUsersRequest;
import org.dr.model.BlockedIp;
import org.dr.model.User;
import org.dr.service.SocSecurityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/soc")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class SocController {

    private final SocSecurityService socSecurityService;

    @GetMapping("/summary")
    public ResponseEntity<Object> getSummary(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }
        return ResponseEntity.ok(socSecurityService.getSocSummary());
    }

    @PostMapping("/block-ip")
    public ResponseEntity<Object> blockIp(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @Valid @RequestBody BlockIpRequest body) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }

        String ip = body.ipAddress().trim();
        String reason = (body.reason() != null && !body.reason().isBlank())
                ? body.reason().trim()
                : "Manual ban via SOC";
        Integer durationHours = body.durationHours();

        BlockedIp saved = socSecurityService.banIp(ip, reason, principal.getEmail(), durationHours);
        return ResponseEntity.ok(Map.of(
                "ipAddress", saved.getIpAddress(),
                "reason", saved.getReason(),
                "blockedBy", saved.getBlockedBy(),
                "blockedAt", saved.getBlockedAt(),
                "expiresAt", saved.getExpiresAt() != null ? saved.getExpiresAt().toString() : "PERMANENT"
        ));
    }

    @DeleteMapping("/block-ip/{ipAddress}")
    public ResponseEntity<Object> unblockIp(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String ipAddress) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }
        boolean removed = socSecurityService.unbanIp(ipAddress, principal.getEmail());
        return ResponseEntity.ok(Map.of("ipAddress", ipAddress, "unbanned", removed));
    }

    @PostMapping("/purge-spam-users")
    public ResponseEntity<Object> purgeSpamUsers(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @Valid @RequestBody(required = false) PurgeSpamUsersRequest body) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }
        String domain = (body != null && body.domain() != null && !body.domain().isBlank())
                ? body.domain()
                : "example.com";
        String ip = SocSecurityService.extractClientIp(request);
        return ResponseEntity.ok(socSecurityService.purgeSpamUsersByDomain(domain, principal.getEmail(), ip));
    }

    private ResponseEntity<Object> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "status", "403",
                "error", "FORBIDDEN",
                "message", "Admin role required"
        ));
    }
}
