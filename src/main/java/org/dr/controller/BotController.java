package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.BotResponse;
import org.dr.dto.bot.BotTokenResponse;
import org.dr.dto.bot.CreateBotRequest;
import org.dr.dto.bot.UpdateBotSettingsRequest;
import org.dr.model.User;
import org.dr.model.enums.SecuritySeverity;
import org.dr.service.BotService;
import org.dr.service.SocSecurityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Authenticated user endpoints for creating and managing custom ChatInLove bots.
 */
@RestController
@RequestMapping("/api/bots")
@RequiredArgsConstructor
public class BotController {

    private final BotService botService;
    private final SocSecurityService socSecurityService;

    @PostMapping
    public ResponseEntity<BotResponse> createBot(
            @AuthenticationPrincipal User currentUser,
            @Valid @RequestBody CreateBotRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(botService.createBot(currentUser, request));
    }

    @GetMapping("/my")
    public ResponseEntity<List<BotResponse>> getMyBots(@AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(botService.getMyBots(currentUser));
    }

    @GetMapping("/featured")
    public ResponseEntity<List<BotResponse>> getFeaturedBots() {
        return ResponseEntity.ok(botService.getFeaturedBots());
    }

    @PutMapping("/{botId}/settings")
    public ResponseEntity<BotResponse> updateBotSettings(
            @PathVariable String botId,
            @AuthenticationPrincipal User currentUser,
            @Valid @RequestBody UpdateBotSettingsRequest request) {
        return ResponseEntity.ok(botService.updateBotSettings(botId, currentUser, request));
    }

    @PostMapping(value = "/{botId}/profile-image", consumes = "multipart/form-data")
    public ResponseEntity<BotResponse> updateBotProfileImage(
            @PathVariable String botId,
            @AuthenticationPrincipal User currentUser,
            @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(botService.updateBotProfileImage(botId, currentUser, file));
    }

    @PostMapping("/{botId}/regenerate-token")
    public ResponseEntity<BotTokenResponse> regenerateToken(
            @PathVariable String botId,
            @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(botService.regenerateToken(botId, currentUser));
    }

    @DeleteMapping("/{botId}")
    public ResponseEntity<Void> deleteBot(
            @PathVariable String botId,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest request) {
        botService.deleteBot(botId, currentUser);
        if (currentUser != null && socSecurityService.isAdminUser(currentUser)) {
            socSecurityService.auditAdminAction(
                    "BOT_DELETED",
                    currentUser.getEmail(),
                    SocSecurityService.extractClientIp(request),
                    "/api/bots/" + botId,
                    "SUCCESS",
                    "Deleted botId=" + botId,
                    SecuritySeverity.MEDIUM,
                    true
            );
        }
        return ResponseEntity.noContent().build();
    }
}
