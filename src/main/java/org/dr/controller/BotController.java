package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.BotResponse;
import org.dr.dto.bot.BotTokenResponse;
import org.dr.dto.bot.CreateBotRequest;
import org.dr.dto.bot.UpdateBotSettingsRequest;
import org.dr.model.User;
import org.dr.service.BotService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Authenticated user endpoints for creating and managing custom ChatInLove bots.
 */
@RestController
@RequestMapping("/api/bots")
@CrossOrigin("*")
@RequiredArgsConstructor
public class BotController {

    private final BotService botService;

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

    @PutMapping("/{botId}/settings")
    public ResponseEntity<BotResponse> updateBotSettings(
            @PathVariable String botId,
            @AuthenticationPrincipal User currentUser,
            @Valid @RequestBody UpdateBotSettingsRequest request) {
        return ResponseEntity.ok(botService.updateBotSettings(botId, currentUser, request));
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
            @AuthenticationPrincipal User currentUser) {
        botService.deleteBot(botId, currentUser);
        return ResponseEntity.noContent().build();
    }
}
