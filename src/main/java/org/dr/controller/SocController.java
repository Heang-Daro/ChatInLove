package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.dr.model.BlockedIp;
import org.dr.model.User;
import org.dr.service.SocSecurityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/soc")
@CrossOrigin("*")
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
            @RequestBody Map<String, Object> body) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }

        String ip = body != null && body.get("ipAddress") != null ? body.get("ipAddress").toString().trim() : "";
        if (ip.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "ipAddress is required"));
        }
        String reason = body.get("reason") != null ? body.get("reason").toString().trim() : "Manual ban via SOC";
        Integer durationHours = null;
        if (body.get("durationHours") != null && !body.get("durationHours").toString().isBlank()) {
            try {
                durationHours = Integer.parseInt(body.get("durationHours").toString().trim());
            } catch (NumberFormatException ignored) {
                durationHours = null;
            }
        }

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
            @RequestBody(required = false) Map<String, String> body) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return forbidden();
        }
        String domain = (body != null && body.get("domain") != null && !body.get("domain").isBlank())
                ? body.get("domain")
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
