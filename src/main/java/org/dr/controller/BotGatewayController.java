package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.BotProfileResponse;
import org.dr.dto.bot.BotSendMessageRequest;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.InvalidCredentialsException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.repository.BotRepository;
import org.dr.service.BotService;
import org.dr.service.MessageService;
import org.dr.util.BotTokenAuthFilter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Public Bot Gateway API authenticated by {@code X-Bot-Token} (bypasses user JWT).
 */
@RestController
@RequestMapping("/api/bot-api")
@RequiredArgsConstructor
public class BotGatewayController {

    private final BotRepository botRepository;
    private final BotService botService;
    private final MessageService messageService;

    @PostMapping("/sendMessage")
    public ResponseEntity<MessageResponse> sendMessage(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @Valid @RequestBody BotSendMessageRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        MessageResponse response = messageService.sendBotMessageFromGateway(
                bot.getBotUser().getId(),
                request.chatId(),
                request.text(),
                request.buttons()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/getMe")
    public ResponseEntity<BotProfileResponse> getMe(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(botService.toBotProfile(bot));
    }

    private Bot resolveAuthenticatedBot(HttpServletRequest httpRequest, String headerToken) {
        if (httpRequest != null) {
            Object attr = httpRequest.getAttribute(BotTokenAuthFilter.AUTHENTICATED_BOT_ATTR);
            if (attr instanceof Bot authenticatedBot) {
                return authenticatedBot;
            }
        }
        if (headerToken == null || headerToken.isBlank()) {
            throw new InvalidCredentialsException("Missing X-Bot-Token header");
        }
        String tokenHash = BotService.hashToken(headerToken.trim());
        Bot bot = botRepository.findByBotTokenHashWithUser(tokenHash)
                .orElseThrow(() -> new InvalidCredentialsException("Invalid bot token"));
        if (!bot.isActive()) {
            throw new UnauthorizedException("Bot is currently disabled");
        }
        return bot;
    }
}
