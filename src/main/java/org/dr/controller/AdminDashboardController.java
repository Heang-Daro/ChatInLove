package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.request.UpdateUserPlanRequest;
import org.dr.model.User;
import org.dr.service.AdminDashboardService;
import org.dr.service.BotEntitlementService;
import org.dr.service.BotService;
import org.dr.service.SocSecurityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Thin ADMIN-only REST controller for the Admin &amp; SOC Dashboard (SRP).
 */
@RestController
@RequestMapping("/api/dashboard")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminDashboardController {

    private final AdminDashboardService adminDashboardService;
    private final SocSecurityService socSecurityService;
    private final BotEntitlementService botEntitlementService;
    private final BotService botService;

    @GetMapping("/overview")
    public ResponseEntity<Map<String, Object>> getOverview(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "status", "403",
                    "error", "FORBIDDEN",
                    "message", "Admin role required. Set ADMIN_EMAILS in environment variables to grant access."
            ));
        }
        return ResponseEntity.ok(adminDashboardService.getOverview(principal));
    }

    @GetMapping("/users")
    public ResponseEntity<Object> getUsers(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String filter) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        return ResponseEntity.ok(adminDashboardService.getUsers(page, size, search, filter));
    }

    @GetMapping("/conversations")
    public ResponseEntity<Object> getConversations(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        return ResponseEntity.ok(adminDashboardService.getConversations(page, size, search));
    }

    @GetMapping("/charts")
    public ResponseEntity<Object> getChartStats(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        return ResponseEntity.ok(adminDashboardService.getChartStats());
    }

    @PatchMapping("/users/{userId}/plan")
    public ResponseEntity<Object> updateUserPlan(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String userId,
            @Valid @RequestBody UpdateUserPlanRequest body) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        User updated = botEntitlementService.updateUserPlan(userId, body.planTier(), body.planExpiresAt());
        return ResponseEntity.ok(Map.of(
                "userId", updated.getId(),
                "planTier", updated.getPlanTier().name(),
                "planExpiresAt", updated.getPlanExpiresAt() != null ? updated.getPlanExpiresAt().toString() : ""
        ));
    }

    @DeleteMapping("/users/{userId}/bot-quota")
    public ResponseEntity<Object> resetUserBotQuota(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String userId) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        botEntitlementService.resetMonthlyQuota(userId);
        return ResponseEntity.ok(Map.of("userId", userId, "reset", true));
    }

    @PatchMapping("/bots/{botId}/verify")
    public ResponseEntity<Object> verifyBot(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String botId,
            @RequestBody Map<String, Boolean> body) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        boolean verified = body == null || Boolean.TRUE.equals(body.getOrDefault("verified", Boolean.TRUE));
        return ResponseEntity.ok(botService.setBotVerified(botId, verified));
    }

    private ResponseEntity<Object> checkAdmin(User principal, HttpServletRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "status", "403",
                    "error", "FORBIDDEN",
                    "message", "Admin role required"
            ));
        }
        return null;
    }
}
