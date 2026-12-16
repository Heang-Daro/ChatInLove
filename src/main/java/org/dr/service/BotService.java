package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.bot.*;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.UserRole;
import org.dr.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Manages the lifecycle of user-created automated bots (CRUD, token issuance/rotation, settings).
 */
@Service
@Slf4j
public class BotService {

    public static final String BOT_TOKEN_PREFIX = "cil_bot_";
    private static final Pattern BOT_USERNAME_PATTERN = Pattern.compile("^[a-z0-9_]{5,50}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Set<String> BLOCKED_WEBHOOK_HOSTS = Set.of(
            "localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]", "169.254.169.254"
    );

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final MessageRepository messageRepository;
    private final PasswordEncoder passwordEncoder;
    private final SocSecurityService socSecurityService;
    private final ProfileMediaService profileMediaService;

    @Value("${app.bots.allow-insecure-webhooks:false}")
    private boolean allowInsecureWebhooks;

    @Value("${app.bots.system-soc-bot-username:system_bot}")
    private String systemSocBotUsername = "system_bot";

    @Autowired
    public BotService(BotRepository botRepository,
                      UserRepository userRepository,
                      ConversationRepository conversationRepository,
                      ConversationMemberRepository conversationMemberRepository,
                      MessageRepository messageRepository,
                      PasswordEncoder passwordEncoder,
                      SocSecurityService socSecurityService,
                      ProfileMediaService profileMediaService) {
        this.botRepository = botRepository;
        this.userRepository = userRepository;
        this.conversationRepository = conversationRepository;
        this.conversationMemberRepository = conversationMemberRepository;
        this.messageRepository = messageRepository;
        this.passwordEncoder = passwordEncoder;
        this.socSecurityService = socSecurityService;
        this.profileMediaService = profileMediaService;
    }

    /** Backwards-compatible constructor for tests without ProfileMediaService. */
    public BotService(BotRepository botRepository,
                      UserRepository userRepository,
                      ConversationRepository conversationRepository,
                      ConversationMemberRepository conversationMemberRepository,
                      MessageRepository messageRepository,
                      PasswordEncoder passwordEncoder,
                      SocSecurityService socSecurityService) {
        this(botRepository, userRepository, conversationRepository, conversationMemberRepository,
                messageRepository, passwordEncoder, socSecurityService, null);
    }

    public BotService(BotRepository botRepository,
                      UserRepository userRepository,
                      ConversationRepository conversationRepository,
                      ConversationMemberRepository conversationMemberRepository,
                      MessageRepository messageRepository,
                      PasswordEncoder passwordEncoder) {
        this(botRepository, userRepository, conversationRepository, conversationMemberRepository, messageRepository, passwordEncoder, null);
    }

    @Transactional
    public BotResponse createBot(User owner, CreateBotRequest request) {
        if (owner == null) {
            throw new UnauthorizedException("Authentication required");
        }
        if (owner.isBot()) {
            throw new UnauthorizedException("Bots cannot create other bots");
        }

        String normalizedUsername = normalizeAndValidateBotUsername(request.username());
        org.dr.service.security.ReservedIdentityValidator.assertNotReserved(request.name(), "bot name");
        if (userRepository.existsByUsernameIgnoreCase(normalizedUsername)) {
            throw new DuplicateResourceException("Bot username is already taken: " + normalizedUsername);
        }

        String syntheticEmail = normalizedUsername + "@bot.chatinlove.local";
        if (userRepository.existsByEmail(syntheticEmail)) {
            throw new DuplicateResourceException("Bot username is already taken: " + normalizedUsername);
        }

        User botUser = User.builder()
                .username(normalizedUsername)
                .displayName(request.name().trim())
                .email(syntheticEmail)
                .passwordHash(passwordEncoder.encode(generateSecureRandomString(32)))
                .role(UserRole.USER)
                .authProvider("BOT")
                .isBot(true)
                .ownerId(owner.getId())
                .build();
        botUser = userRepository.save(botUser);

        String rawToken = generateUniqueBotToken();
        Bot bot = Bot.builder()
                .botUser(botUser)
                .name(request.name().trim())
                .description(request.description() != null ? request.description().trim() : null)
                .botTokenHash(hashToken(rawToken))
                .commands(new ArrayList<>())
                .autoReplyRules(new ArrayList<>())
                .isActive(true)
                .build();
        bot = botRepository.save(bot);

        log.info("[BotPlatform] User {} created bot {} (@{})", owner.getId(), bot.getId(), botUser.getUsername());
        return toBotResponse(bot, rawToken);
    }

    @Transactional(readOnly = true)
    public List<BotResponse> getMyBots(User owner) {
        if (owner == null) {
            throw new UnauthorizedException("Authentication required");
        }
        return botRepository.findByOwnerIdOrderByCreatedAtDesc(owner.getId())
                .stream()
                .map(this::toBotResponse)
                .toList();
    }

    @Transactional
    public BotResponse updateBotSettings(String botId, User owner, UpdateBotSettingsRequest request) {
        Bot bot = requireOwnedBot(botId, owner);

        if (request.name() != null && !request.name().isBlank()) {
            if (!bot.isOfficial() && !bot.isSystem()) {
                org.dr.service.security.ReservedIdentityValidator.assertNotReserved(request.name(), "bot name");
            }
            String trimmedName = request.name().trim();
            bot.setName(trimmedName);
            if (bot.getBotUser() != null) {
                bot.getBotUser().setDisplayName(trimmedName);
                userRepository.save(bot.getBotUser());
            }
        }
        if (request.description() != null) {
            bot.setDescription(request.description().isBlank() ? null : request.description().trim());
        }
        if (request.webhookUrl() != null) {
            if (request.webhookUrl().isBlank()) {
                bot.setWebhookUrl(null);
            } else {
                String trimmedUrl = request.webhookUrl().trim();
                validateWebhookUrl(trimmedUrl);
                bot.setWebhookUrl(trimmedUrl);
            }
        }
        if (request.webhookSecret() != null) {
            bot.setWebhookSecret(request.webhookSecret().isBlank() ? null : request.webhookSecret().trim());
        }
        if (request.commands() != null) {
            List<BotCommandDto> normalized = request.commands().stream()
                    .map(c -> new BotCommandDto(
                            c.command().trim().startsWith("/") ? c.command().trim() : "/" + c.command().trim(),
                            c.description().trim()))
                    .toList();
            bot.setCommands(new ArrayList<>(normalized));
        }
        if (request.autoReplyRules() != null) {
            List<BotAutoReplyRuleDto> normalized = request.autoReplyRules().stream()
                    .map(r -> new BotAutoReplyRuleDto(r.trigger().trim(), r.response()))
                    .toList();
            bot.setAutoReplyRules(new ArrayList<>(normalized));
        }
        boolean isPrivilegedBot = bot.isOfficial() || bot.isSystem() || owner.getRole() == UserRole.ADMIN;
        if (!isPrivilegedBot) {
            if (Boolean.TRUE.equals(request.receiveAllGroupMessages())) {
                throw new UnauthorizedException("Only official app bots can enable receiveAllGroupMessages");
            }
            if (Boolean.TRUE.equals(request.allowVoice())) {
                throw new UnauthorizedException("Only official app bots can enable voice messaging");
            }
            if (Boolean.TRUE.equals(request.allowCalls())) {
                throw new UnauthorizedException("Only official app bots can enable bot calls");
            }
        }

        if (request.isActive() != null) {
            bot.setActive(request.isActive());
        }
        if (request.allowCalls() != null) {
            bot.setAllowCalls(request.allowCalls());
        }
        if (request.allowVoice() != null) {
            bot.setAllowVoice(request.allowVoice());
        }
        if (request.allowFiles() != null) {
            bot.setAllowFiles(request.allowFiles());
        }
        if (request.allowGroupInvite() != null) {
            bot.setAllowGroupInvite(request.allowGroupInvite());
        }
        if (request.receiveAllGroupMessages() != null) {
            bot.setReceiveAllGroupMessages(request.receiveAllGroupMessages());
        }

        bot = botRepository.save(bot);
        log.info("[BotPlatform] Updated settings for bot {} (active={}, hasWebhook={})",
                bot.getId(), bot.isActive(), bot.getWebhookUrl() != null);
        return toBotResponse(bot);
    }

    @Transactional
    public BotTokenResponse regenerateToken(String botId, User owner) {
        Bot bot = requireOwnedBot(botId, owner);
        String rawToken = generateUniqueBotToken();
        bot.setBotTokenHash(hashToken(rawToken));
        bot = botRepository.saveAndFlush(bot);
        log.info("[BotPlatform] Regenerated token for bot {} by owner {}", bot.getId(), owner.getId());
        return BotTokenResponse.builder()
                .botId(bot.getId())
                .botToken(rawToken)
                .updatedAt(bot.getUpdatedAt())
                .build();
    }

    @Transactional
    public void deleteBot(String botId, User owner) {
        Bot bot = requireOwnedBot(botId, owner);
        User botUser = bot.getBotUser();
        String botUserId = botUser.getId();

        // 1. Delete Bot row first
        botRepository.delete(bot);
        botRepository.flush();

        // 2. Clean up conversations, messages, and memberships so FK constraints never block deletion
        List<ConversationMember> memberships = conversationMemberRepository.findByUserIdWithConversation(botUserId);
        Set<String> privateConversationIds = new HashSet<>();
        for (ConversationMember cm : memberships) {
            Conversation conv = cm.getConversation();
            if (conv != null && conv.getType() == ConversationType.PRIVATE) {
                privateConversationIds.add(conv.getId());
            }
        }

        for (String privateConvId : privateConversationIds) {
            messageRepository.deleteByConversationId(privateConvId);
            conversationMemberRepository.deleteByConversationId(privateConvId);
            conversationRepository.deleteById(privateConvId);
        }

        messageRepository.deleteBySenderId(botUserId);
        conversationMemberRepository.deleteByUserId(botUserId);
        userRepository.delete(botUser);

        log.info("[BotPlatform] Deleted bot {} and bot user {} by owner {}", botId, botUserId, owner.getId());
    }

    @Transactional(readOnly = true)
    public BotProfileResponse toBotProfile(Bot bot) {
        return BotProfileResponse.builder()
                .id(bot.getId())
                .botUserId(bot.getBotUser().getId())
                .name(bot.getName())
                .username(bot.getBotUser().getUsername())
                .description(bot.getDescription())
                .isBot(true)
                .isActive(bot.isActive())
                .commands(bot.getCommands() != null ? List.copyOf(bot.getCommands()) : List.of())
                .createdAt(bot.getCreatedAt())
                .build();
    }

    private Bot requireOwnedBot(String botId, User owner) {
        if (owner == null) {
            throw new UnauthorizedException("Authentication required");
        }
        Bot bot = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found: " + botId));
        if (bot.getBotUser() == null || !owner.getId().equals(bot.getBotUser().getOwnerId())) {
            throw new UnauthorizedException("Only the bot owner can manage this bot");
        }
        if (bot.isSystem()) {
            if (socSecurityService != null && !socSecurityService.isAdminUser(owner)) {
                throw new UnauthorizedException("Only an admin owner can manage the system bot");
            }
        }
        return bot;
    }

    String normalizeAndValidateBotUsername(String rawUsername) {
        if (rawUsername == null || rawUsername.isBlank()) {
            throw new IllegalArgumentException("Bot username is required");
        }
        String normalized = rawUsername.trim().toLowerCase(Locale.ROOT);
        String reservedSoc = (systemSocBotUsername == null || systemSocBotUsername.isBlank())
                ? "system_bot" : systemSocBotUsername.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("system_bot") || normalized.equals(reservedSoc) || normalized.equals("in_love")) {
            throw new IllegalArgumentException("Username '" + normalized + "' is reserved for system bots");
        }
        if (!normalized.endsWith("_bot")) {
            throw new IllegalArgumentException("Bot username must end with '_bot' (e.g. love_helper_bot)");
        }
        if (!BOT_USERNAME_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "Bot username must be 5-50 characters containing only lowercase letters, digits, and underscores");
        }
        if (normalized.equals("_bot")) {
            throw new IllegalArgumentException("Bot username must have characters before '_bot'");
        }
        return normalized;
    }

    void validateWebhookUrl(String url) {
        org.dr.util.WebhookSecurityValidator.validateWebhookUrl(url, allowInsecureWebhooks);
    }

    public static String hashToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private String generateUniqueBotToken() {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = BOT_TOKEN_PREFIX + generateSecureRandomString(32);
            if (!botRepository.existsByBotTokenHash(hashToken(candidate))) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique bot token");
    }

    private static String generateSecureRandomString(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Transactional
    public BotResponse updateBotProfileImage(String botId, User currentUser, MultipartFile file) {
        if (profileMediaService == null) {
            throw new IllegalStateException("Profile media service is not available");
        }
        Bot bot = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found"));
        User botUser = bot.getBotUser();
        boolean isOwner = currentUser != null && botUser.getOwnerId() != null
                && botUser.getOwnerId().equals(currentUser.getId());
        boolean isAdmin = currentUser != null && socSecurityService.isAdminUser(currentUser);
        if (!isOwner && !isAdmin) {
            throw new UnauthorizedException("Only the bot owner can update this bot's profile image");
        }
        if ((bot.isOfficial() || bot.isSystem()) && !isAdmin) {
            throw new UnauthorizedException("System or official bot profile cannot be modified");
        }
        profileMediaService.uploadProfileImage(botUser.getId(), file);
        Bot refreshed = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found"));
        return toBotResponse(refreshed);
    }

    @Transactional(readOnly = true)
    public List<BotResponse> getFeaturedBots() {
        return botRepository.findFeaturedActiveBotsWithUser().stream()
                .map(this::toPublicBotResponse)
                .toList();
    }

    @Transactional
    public BotResponse setBotFeatured(String botId, boolean featured) {
        Bot bot = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found"));
        bot.setFeatured(featured);
        return toBotResponse(botRepository.save(bot));
    }

    @Transactional
    public BotResponse setBotVerified(String botId, boolean verified) {
        Bot bot = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found"));
        bot.setVerified(verified);
        if (bot.getBotUser() != null) {
            bot.getBotUser().setVerified(verified);
            userRepository.save(bot.getBotUser());
        }
        return toBotResponse(botRepository.save(bot));
    }

    @Transactional(readOnly = true)
    public List<AdminOwnBotResponse> getAdminOwnBots(User admin) {
        if (admin == null || admin.getId() == null) {
            return List.of();
        }
        return botRepository.findByOwnerIdOrderByCreatedAtDesc(admin.getId()).stream()
                .map(this::toAdminOwnBotResponse)
                .toList();
    }

    @Transactional
    public AdminOwnBotResponse updateAdminOwnBotConfig(String botId, User admin, AdminOwnBotConfigRequest request) {
        if (admin == null || admin.getRole() != UserRole.ADMIN) {
            throw new UnauthorizedException("Admin role required");
        }
        Bot bot = botRepository.findByIdWithUser(botId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot not found"));
        String ownerId = bot.getBotUser() != null ? bot.getBotUser().getOwnerId() : null;
        if (!admin.getId().equals(ownerId)) {
            throw new UnauthorizedException("You can only configure bots owned by your own admin account");
        }
        if (request != null) {
            if (request.isActive() != null) bot.setActive(request.isActive());
            if (request.isOfficial() != null) bot.setOfficial(request.isOfficial());
            if (request.isVerified() != null) {
                bot.setVerified(request.isVerified());
                if (bot.getBotUser() != null) {
                    bot.getBotUser().setVerified(request.isVerified());
                    userRepository.save(bot.getBotUser());
                }
            }
            if (request.isFeatured() != null) bot.setFeatured(request.isFeatured());
            if (request.receiveAllGroupMessages() != null) bot.setReceiveAllGroupMessages(request.receiveAllGroupMessages());
            if (request.allowVoice() != null) bot.setAllowVoice(request.allowVoice());
            if (request.allowFiles() != null) bot.setAllowFiles(request.allowFiles());
            if (request.allowCalls() != null) bot.setAllowCalls(request.allowCalls());
            if (request.allowGroupInvite() != null) bot.setAllowGroupInvite(request.allowGroupInvite());
        }
        Bot saved = botRepository.save(bot);
        log.info("[AdminDashboard] Admin {} updated own bot {} (official={}, verified={}, allGroup={})",
                admin.getId(), saved.getId(), saved.isOfficial(), saved.isVerified(), saved.isReceiveAllGroupMessages());
        return toAdminOwnBotResponse(saved);
    }

    private AdminOwnBotResponse toAdminOwnBotResponse(Bot bot) {
        User botUser = bot.getBotUser();
        return AdminOwnBotResponse.builder()
                .id(bot.getId())
                .botUserId(botUser.getId())
                .name(bot.getName())
                .username(botUser.getUsername())
                .profileImageUrl(botUser.getProfileImageUrl())
                .webhookUrl(bot.getWebhookUrl())
                .isActive(bot.isActive())
                .isOfficial(bot.isOfficial())
                .isVerified(bot.isVerified())
                .isFeatured(bot.isFeatured())
                .receiveAllGroupMessages(bot.isReceiveAllGroupMessages())
                .allowVoice(bot.isAllowVoice())
                .allowFiles(bot.isAllowFiles())
                .allowCalls(bot.isAllowCalls())
                .allowGroupInvite(bot.isAllowGroupInvite())
                .createdAt(bot.getCreatedAt())
                .build();
    }

    private BotResponse toBotResponse(Bot bot) {
        return toBotResponse(bot, null);
    }

    private BotResponse toBotResponse(Bot bot, String rawToken) {
        User botUser = bot.getBotUser();
        return BotResponse.builder()
                .id(bot.getId())
                .botUserId(botUser.getId())
                .name(bot.getName())
                .username(botUser.getUsername())
                .profileImageUrl(botUser.getProfileImageUrl())
                .description(bot.getDescription())
                .ownerId(botUser.getOwnerId())
                .botToken(rawToken)
                .webhookUrl(bot.getWebhookUrl())
                .hasWebhookSecret(bot.getWebhookSecret() != null && !bot.getWebhookSecret().isBlank())
                .commands(bot.getCommands() != null ? List.copyOf(bot.getCommands()) : List.of())
                .autoReplyRules(bot.getAutoReplyRules() != null ? List.copyOf(bot.getAutoReplyRules()) : List.of())
                .isActive(bot.isActive())
                .isVerified(bot.isVerified())
                .isFeatured(bot.isFeatured())
                .allowCalls(bot.isAllowCalls())
                .allowVoice(bot.isAllowVoice())
                .allowFiles(bot.isAllowFiles())
                .allowGroupInvite(bot.isAllowGroupInvite())
                .receiveAllGroupMessages(bot.isReceiveAllGroupMessages())
                .createdAt(bot.getCreatedAt())
                .updatedAt(bot.getUpdatedAt())
                .build();
    }

    private BotResponse toPublicBotResponse(Bot bot) {
        User botUser = bot.getBotUser();
        return BotResponse.builder()
                .id(bot.getId())
                .botUserId(botUser.getId())
                .name(bot.getName())
                .username(botUser.getUsername())
                .profileImageUrl(botUser.getProfileImageUrl())
                .description(bot.getDescription())
                .commands(bot.getCommands() != null ? List.copyOf(bot.getCommands()) : List.of())
                .isActive(bot.isActive())
                .isVerified(bot.isVerified())
                .isFeatured(bot.isFeatured())
                .allowCalls(bot.isAllowCalls())
                .allowVoice(bot.isAllowVoice())
                .allowFiles(bot.isAllowFiles())
                .allowGroupInvite(bot.isAllowGroupInvite())
                .receiveAllGroupMessages(bot.isReceiveAllGroupMessages())
                .createdAt(bot.getCreatedAt())
                .updatedAt(bot.getUpdatedAt())
                .build();
    }
}
