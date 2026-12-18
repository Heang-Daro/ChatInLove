package org.dr.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.BotChatActionRequest;
import org.dr.dto.bot.BotEntitlementResponse;
import org.dr.dto.bot.BotHandoffRequest;
import org.dr.dto.bot.BotProfileResponse;
import org.dr.dto.bot.BotSendMessageRequest;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.dto.integration.*;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.InvalidCredentialsException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.enums.MessageType;
import org.dr.repository.BotRepository;
import org.dr.service.BotEntitlementService;
import org.dr.service.BotService;
import org.dr.service.FileService;
import org.dr.service.MessageService;
import org.dr.service.integration.CodeBridgeService;
import org.dr.service.integration.GitHubIntegrationService;
import org.dr.util.BotTokenAuthFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * Public Bot Gateway API authenticated by {@code X-Bot-Token} (bypasses user JWT).
 */
@RestController
@RequestMapping("/api/bot-api")
public class BotGatewayController {

    private final BotRepository botRepository;
    private final BotService botService;
    private final MessageService messageService;
    private final FileService fileService;
    private final BotEntitlementService botEntitlementService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private GitHubIntegrationService gitHubIntegrationService;

    @Autowired(required = false)
    private CodeBridgeService codeBridgeService;

    @Autowired
    public BotGatewayController(BotRepository botRepository,
                                BotService botService,
                                MessageService messageService,
                                FileService fileService,
                                BotEntitlementService botEntitlementService,
                                ObjectMapper objectMapper) {
        this.botRepository = botRepository;
        this.botService = botService;
        this.messageService = messageService;
        this.fileService = fileService;
        this.botEntitlementService = botEntitlementService;
        this.objectMapper = objectMapper;
    }

    /** Backwards-compatible constructor for unit/integration tests without media/entitlement beans. */
    public BotGatewayController(BotRepository botRepository,
                                BotService botService,
                                MessageService messageService) {
        this(botRepository, botService, messageService, null, null, new ObjectMapper());
    }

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
                request.buttons(),
                request.messageType(),
                request.mediaUrl(),
                request.fileName(),
                request.mimeType(),
                request.fileSize()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/sendChatAction")
    public ResponseEntity<java.util.Map<String, Object>> sendChatAction(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @Valid @RequestBody BotChatActionRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        String normalizedAction = request.action() == null ? "TYPING" : request.action().trim().toUpperCase();
        boolean isTyping = request.isTyping() != null
                ? request.isTyping()
                : !("STOP_TYPING".equals(normalizedAction) || "CANCEL".equals(normalizedAction));
        String conversationId = messageService.sendBotChatAction(
                bot.getBotUser().getId(),
                request.chatId(),
                isTyping
        );
        return ResponseEntity.ok(java.util.Map.of(
                "ok", true,
                "conversationId", conversationId,
                "action", normalizedAction,
                "isTyping", isTyping
        ));
    }

    @PostMapping("/markRead")
    public ResponseEntity<java.util.Map<String, Object>> markRead(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @Valid @RequestBody BotChatActionRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        String conversationId = messageService.markBotConversationAsRead(
                bot.getBotUser().getId(),
                request.chatId()
        );
        return ResponseEntity.ok(java.util.Map.of(
                "ok", true,
                "conversationId", conversationId,
                "isRead", true
        ));
    }

    @PostMapping(value = "/sendMedia", consumes = "multipart/form-data")
    public ResponseEntity<MessageResponse> sendMedia(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @RequestParam("chatId") String chatId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "caption", required = false) String caption,
            @RequestParam(value = "messageType", required = false) MessageType messageType,
            @RequestParam(value = "buttons", required = false) String buttonsJson) throws IOException {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("file is required");
        }
        FileService.UploadResult uploaded = fileService.upload(file);
        MessageType resolvedType = (messageType != null && messageType != MessageType.TEXT)
                ? messageType
                : uploaded.messageType();
        List<List<InlineKeyboardButtonDto>> buttons = parseButtons(buttonsJson);

        MessageResponse response = messageService.sendBotMessageFromGateway(
                bot.getBotUser().getId(),
                chatId,
                caption,
                buttons,
                resolvedType,
                uploaded.fileUrl(),
                uploaded.originalName(),
                file.getContentType(),
                file.getSize()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/handoff")
    public ResponseEntity<MessageResponse> handoffToOfficialBot(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @Valid @RequestBody BotHandoffRequest request) {
        Bot sourceBot = resolveAuthenticatedBot(httpRequest, headerToken);
        String cleanTargetUsername = request.targetBotUsername().trim().replaceFirst("^@", "");
        Bot targetBot = botRepository.findByBotUsernameIgnoreCase(cleanTargetUsername)
                .orElseThrow(() -> new org.dr.exception.ResourceNotFoundException(
                        "Target bot not found: @" + cleanTargetUsername));
        MessageResponse response = messageService.sendOfficialBotHandoff(
                sourceBot,
                targetBot,
                request.targetUserId(),
                request.sourceConversationId(),
                request.userMessage(),
                request.greetingText()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/users/{userId}/entitlement")
    public ResponseEntity<BotEntitlementResponse> getUserEntitlement(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(botEntitlementService.getEntitlement(bot, userId));
    }

    @PostMapping("/users/{userId}/consume-quota")
    public ResponseEntity<BotEntitlementResponse> consumeUserQuota(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(botEntitlementService.consumeQuota(bot, userId));
    }

    // ── Official Bot User Integrations: GitHub & Local Code Bridge ─────────────

    @GetMapping("/users/{userId}/github/status")
    public ResponseEntity<GitHubConnectionStatusResponse> getUserGitHubStatus(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(gitHubIntegrationService.getBotUserStatus(bot, userId));
    }

    @GetMapping("/users/{userId}/github/repos")
    public ResponseEntity<List<java.util.Map<String, Object>>> listUserGitHubRepos(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "perPage", defaultValue = "30") int perPage) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(gitHubIntegrationService.listUserRepos(bot, userId, page, perPage));
    }

    @GetMapping("/users/{userId}/github/contents")
    public ResponseEntity<Object> getUserGitHubContents(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @RequestParam("owner") String owner,
            @RequestParam("repo") String repo,
            @RequestParam(value = "path", defaultValue = "") String path,
            @RequestParam(value = "ref", required = false) String ref) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(gitHubIntegrationService.getRepoContents(bot, userId, owner, repo, path, ref));
    }

    @PutMapping("/users/{userId}/github/contents")
    public ResponseEntity<java.util.Map<String, Object>> commitUserGitHubFile(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @Valid @RequestBody GitHubCommitFileRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(gitHubIntegrationService.commitRepoFile(bot, userId, request));
    }

    @PostMapping("/users/{userId}/github/pulls")
    public ResponseEntity<java.util.Map<String, Object>> createUserGitHubPullRequest(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @Valid @RequestBody GitHubCreatePrRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(gitHubIntegrationService.createPullRequest(bot, userId, request));
    }

    @PostMapping("/users/{userId}/code-bridge/pair")
    public ResponseEntity<CodeBridgeStatusResponse> pairUserCodeBridge(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @Valid @RequestBody CodeBridgePairRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(codeBridgeService.pairFromBot(bot, userId, request.pairingCode()));
    }

    @GetMapping("/users/{userId}/code-bridge/status")
    public ResponseEntity<List<CodeBridgeStatusResponse>> listUserCodeBridges(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(codeBridgeService.listUserBridgesForBot(bot, userId));
    }

    @PostMapping("/users/{userId}/code-bridge/exec")
    public ResponseEntity<java.util.Map<String, Object>> execUserCodeBridge(
            HttpServletRequest httpRequest,
            @RequestHeader(value = BotTokenAuthFilter.BOT_TOKEN_HEADER, required = false) String headerToken,
            @PathVariable String userId,
            @Valid @RequestBody CodeBridgeExecRequest request) {
        Bot bot = resolveAuthenticatedBot(httpRequest, headerToken);
        return ResponseEntity.ok(codeBridgeService.executeBotCommand(bot, userId, request));
    }

    private List<List<InlineKeyboardButtonDto>> parseButtons(String buttonsJson) {
        if (buttonsJson == null || buttonsJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(buttonsJson, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid buttons JSON format");
        }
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
