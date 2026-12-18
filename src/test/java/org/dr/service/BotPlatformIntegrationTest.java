package org.dr.service;

import org.dr.controller.BotGatewayController;
import org.dr.dto.bot.*;
import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.MessageType;
import org.dr.model.enums.UserRole;
import org.dr.repository.*;
import org.dr.util.BotTokenAuthFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.bots.allow-insecure-webhooks=true"
})
@Import(ConversationService.class)
class BotPlatformIntegrationTest {

    @Autowired private BotRepository botRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository conversationMemberRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private WebhookOutboxRepository webhookOutboxRepository;
    @Autowired private ConversationService conversationService;
    @Autowired private TestEntityManager entityManager;

    private RecordingMessagingTemplate messagingTemplate;
    private List<BotIncomingMessageEvent> publishedBotEvents;
    private BotService botService;
    private MessageService messageService;
    private BotGatewayController botGatewayController;
    private BotTokenAuthFilter botTokenAuthFilter;

    private User owner;
    private User otherUser;

    @BeforeEach
    void setUp() {
        messagingTemplate = new RecordingMessagingTemplate();
        publishedBotEvents = new ArrayList<>();
        ApplicationEventPublisher capturingPublisher = event -> {
            if (event instanceof BotIncomingMessageEvent botEvent) {
                publishedBotEvents.add(botEvent);
            }
        };

        PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
        SocSecurityService socSecurityService = new SocSecurityService(
                null, null, userRepository, null, event -> {}
        );
        botService = new BotService(
                botRepository,
                userRepository,
                conversationRepository,
                conversationMemberRepository,
                messageRepository,
                passwordEncoder,
                socSecurityService
        );
        org.springframework.test.util.ReflectionTestUtils.setField(botService, "allowInsecureWebhooks", true);

        StorageUrlService storageUrlService = new StorageUrlService();
        PresenceService presenceService = new PresenceService(messagingTemplate);
        FcmService fcmService = new FcmService();

        messageService = new MessageService(
                messageRepository,
                conversationRepository,
                conversationService,
                conversationMemberRepository,
                userRepository,
                messagingTemplate,
                storageUrlService,
                presenceService,
                fcmService,
                capturingPublisher
        );

        botGatewayController = new BotGatewayController(botRepository, botService, messageService);
        botTokenAuthFilter = new BotTokenAuthFilter(botRepository);

        owner = persistHumanUser("alice", "alice@chatinlove.test");
        otherUser = persistHumanUser("bob", "bob@chatinlove.test");
        entityManager.flush();
    }

    private User persistHumanUser(String username, String email) {
        return entityManager.persist(User.builder()
                .username(username)
                .email(email)
                .passwordHash("encoded")
                .role(UserRole.USER)
                .isBot(false)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
    }

    @Test
    @DisplayName("Creates a bot with _bot suffix, cil_bot_ token, and enforces uniqueness and ownership")
    void createBotAndEnforceValidation() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Love Helper", "love_helper_bot", "Helps couples plan dates"));

        assertThat(created.id()).isNotBlank();
        assertThat(created.botUserId()).isNotBlank();
        assertThat(created.username()).isEqualTo("love_helper_bot");
        assertThat(created.name()).isEqualTo("Love Helper");
        assertThat(created.ownerId()).isEqualTo(owner.getId());
        assertThat(created.botToken()).startsWith("cil_bot_");
        assertThat(created.isActive()).isTrue();
        assertThat(created.createdAt()).isNotNull();

        User botUser = userRepository.findById(created.botUserId()).orElseThrow();
        assertThat(botUser.isBot()).isTrue();
        assertThat(botUser.getOwnerId()).isEqualTo(owner.getId());

        // Missing _bot suffix rejected
        assertThatThrownBy(() -> botService.createBot(owner,
                new CreateBotRequest("Bad Bot", "love_helper", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("_bot");

        // Duplicate username rejected
        assertThatThrownBy(() -> botService.createBot(otherUser,
                new CreateBotRequest("Duplicate", "LOVE_HELPER_BOT", null)))
                .isInstanceOf(DuplicateResourceException.class);

        assertThat(botService.getMyBots(owner)).hasSize(1);
        assertThat(botService.getMyBots(otherUser)).isEmpty();
    }

    @Test
    @DisplayName("Reserves system_bot username and protects system bot management to admin owner only")
    void systemBotProtectionAndReservation() {
        // 1. Reserving system_bot username on create
        assertThatThrownBy(() -> botService.createBot(owner,
                new CreateBotRequest("System Bot", "system_bot", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved");

        // 2. Persist a system bot marked as isSystem = true
        User botUser = entityManager.persist(User.builder()
                .username("my_system_bot")
                .email("my_system_bot@bot.chatinlove.local")
                .passwordHash("encoded")
                .role(UserRole.USER)
                .authProvider("BOT")
                .isBot(true)
                .ownerId(owner.getId())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        Bot sysBot = entityManager.persist(Bot.builder()
                .botUser(botUser)
                .name("System Bot")
                .description("SOC System Bot")
                .botTokenHash(BotService.hashToken("cil_bot_systemtoken123"))
                .commands(new ArrayList<>())
                .autoReplyRules(new ArrayList<>())
                .isActive(true)
                .isSystem(true)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();

        // 3. Non-admin owner attempts to regenerate token or edit system bot -> UnauthorizedException
        assertThat(owner.getRole()).isEqualTo(UserRole.USER);
        assertThatThrownBy(() -> botService.regenerateToken(sysBot.getId(), owner))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("admin owner");

        assertThatThrownBy(() -> botService.deleteBot(sysBot.getId(), owner))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("admin owner");

        // 4. Admin owner can manage system bot
        User adminOwner = persistHumanUser("adminuser", "admin@chatinlove.test");
        adminOwner.setRole(UserRole.ADMIN);
        entityManager.persist(adminOwner);
        botUser.setOwnerId(adminOwner.getId());
        entityManager.flush();

        BotTokenResponse tokenRes = botService.regenerateToken(sysBot.getId(), adminOwner);
        assertThat(tokenRes.botToken()).isNotBlank();
    }

    @Test
    @DisplayName("Owner can regenerate token and update settings; non-owner is denied")
    void regenerateTokenAndUpdateSettings() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Helper", "helper_bot", null));
        String originalToken = created.botToken();

        // Non-owner rejected
        assertThatThrownBy(() -> botService.regenerateToken(created.id(), otherUser))
                .isInstanceOf(UnauthorizedException.class);

        // Owner regenerates token
        BotTokenResponse rotated = botService.regenerateToken(created.id(), owner);
        assertThat(rotated.botToken()).startsWith("cil_bot_");
        assertThat(rotated.botToken()).isNotEqualTo(originalToken);
        assertThat(botRepository.findByBotTokenHashWithUser(BotService.hashToken(originalToken))).isEmpty();
        assertThat(botRepository.findByBotTokenHashWithUser(BotService.hashToken(rotated.botToken()))).isPresent();

        // Rejects insecure / localhost webhook URLs when allowInsecureWebhooks is false
        org.springframework.test.util.ReflectionTestUtils.setField(botService, "allowInsecureWebhooks", false);
        assertThatThrownBy(() -> botService.updateBotSettings(created.id(), owner,
                new UpdateBotSettingsRequest(null, null, "http://localhost:8080/hook", null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        org.springframework.test.util.ReflectionTestUtils.setField(botService, "allowInsecureWebhooks", true);

        // Valid HTTPS settings update persists JSON commands and auto-reply rules
        BotResponse updated = botService.updateBotSettings(created.id(), owner,
                new UpdateBotSettingsRequest(
                        null,
                        "Updated desc",
                        "https://hooks.example-bot.test/updates",
                        "my-secret-token",
                        List.of(new BotCommandDto("/start", "Start conversation")),
                        List.of(new BotAutoReplyRuleDto("/start", "Welcome to Love Helper!")),
                        true
                ));

        assertThat(updated.webhookUrl()).isEqualTo("https://hooks.example-bot.test/updates");
        assertThat(updated.hasWebhookSecret()).isTrue();
        assertThat(updated.commands()).hasSize(1);
        assertThat(updated.autoReplyRules()).hasSize(1);
    }

    @Test
    @DisplayName("Messaging a bot triggers auto-reply broadcast over STOMP and webhook POST with secret header")
    void incomingMessageTriggersAutoReplyAndWebhookWithoutInfiniteLoop() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Auto Bot", "auto_reply_bot", null));

        botService.updateBotSettings(created.id(), owner, new UpdateBotSettingsRequest(
                null,
                null,
                "https://hooks.example-bot.test/webhook",
                "secret-xyz",
                List.of(new BotCommandDto("/start", "Greet user")),
                List.of(new BotAutoReplyRuleDto("/start", "Hello! How can I help you today?")),
                true
        ));
        entityManager.flush();

        // Human sends /start to the bot (private chat auto-accepted for bots)
        MessageResponse userMsg = messageService.sendPrivateMessage(
                otherUser.getId(),
                new CreatePrivateConversationRequest(created.botUserId()),
                new SendMessageRequest("/start", MessageType.TEXT)
        );

        assertThat(publishedBotEvents).hasSize(1);
        BotIncomingMessageEvent event = publishedBotEvents.get(0);
        assertThat(event.botUserId()).isEqualTo(created.botUserId());
        assertThat(event.senderId()).isEqualTo(otherUser.getId());
        assertThat(event.text()).isEqualTo("/start");

        // Configure RestClient backed by MockRestServiceServer to verify webhook POST
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer mockWebhookServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        mockWebhookServer.expect(requestTo("https://hooks.example-bot.test/webhook"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(BotDispatchService.WEBHOOK_SECRET_HEADER, "secret-xyz"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.updateId").value(userMsg.id()))
                .andExpect(jsonPath("$.message.messageId").value(userMsg.id()))
                .andExpect(jsonPath("$.message.chatId").value(otherUser.getId()))
                .andExpect(jsonPath("$.message.sender.id").value(otherUser.getId()))
                .andExpect(jsonPath("$.message.sender.name").value("bob"))
                .andExpect(jsonPath("$.message.text").value("/start"))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        BotDispatchService dispatchService = new BotDispatchService(
                botRepository, messageService, restClientBuilder.build());
        org.springframework.test.util.ReflectionTestUtils.setField(dispatchService, "allowInsecureWebhooks", true);

        publishedBotEvents.clear();
        messagingTemplate.clear();

        dispatchService.dispatchToBot(event);

        // 1. Webhook verified
        mockWebhookServer.verify();

        // 2. Auto-reply saved and broadcast over STOMP to human user
        assertThat(messagingTemplate.topicMessages).anySatisfy(sent -> {
            assertThat(sent.destination()).isEqualTo("/topic/conversations/" + userMsg.conversationId());
            MessageResponse reply = (MessageResponse) sent.payload();
            assertThat(reply.senderId()).isEqualTo(created.botUserId());
            assertThat(reply.content()).isEqualTo("Hello! How can I help you today?");
        });
        assertThat(messagingTemplate.userMessages).anySatisfy(sent -> {
            assertThat(sent.user()).isEqualTo(otherUser.getId());
            assertThat(sent.destination()).isEqualTo("/queue/messages");
        });

        // 3. Infinite loop guard: bot's reply must NEVER publish another BotIncomingMessageEvent
        assertThat(publishedBotEvents).isEmpty();
    }

    @Test
    @DisplayName("Public Bot Gateway authenticates X-Bot-Token, returns /getMe, and broadcasts /sendMessage with buttons")
    void publicBotGatewayAuthAndSendMessageWithButtons() throws Exception {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Shop Bot", "shop_helper_bot", "Store assistant"));
        botService.updateBotSettings(created.id(), owner, new UpdateBotSettingsRequest(
                null, null, null, null,
                List.of(new BotCommandDto("/menu", "Show products")),
                null, true
        ));
        entityManager.flush();

        // 1. Filter rejects missing token with 401
        MockHttpServletRequest missingReq = new MockHttpServletRequest("GET", "/api/bot-api/getMe");
        MockHttpServletResponse missingRes = new MockHttpServletResponse();
        botTokenAuthFilter.doFilter(missingReq, missingRes, new MockFilterChain());
        assertThat(missingRes.getStatus()).isEqualTo(401);

        // 2. Filter rejects invalid token with 401
        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/api/bot-api/getMe");
        badReq.addHeader(BotTokenAuthFilter.BOT_TOKEN_HEADER, "cil_bot_invalid");
        MockHttpServletResponse badRes = new MockHttpServletResponse();
        botTokenAuthFilter.doFilter(badReq, badRes, new MockFilterChain());
        assertThat(badRes.getStatus()).isEqualTo(401);

        // 3. Filter authenticates valid token and attaches Bot
        MockHttpServletRequest validReq = new MockHttpServletRequest("POST", "/api/bot-api/sendMessage");
        validReq.addHeader(BotTokenAuthFilter.BOT_TOKEN_HEADER, created.botToken());
        MockHttpServletResponse validRes = new MockHttpServletResponse();
        botTokenAuthFilter.doFilter(validReq, validRes, new MockFilterChain());
        assertThat(validRes.getStatus()).isEqualTo(200);
        assertThat(validReq.getAttribute(BotTokenAuthFilter.AUTHENTICATED_BOT_ATTR)).isInstanceOf(Bot.class);

        // 4. GET /api/bot-api/getMe returns profile & commands
        ResponseEntity<BotProfileResponse> meRes = botGatewayController.getMe(validReq, created.botToken());
        assertThat(meRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(meRes.getBody()).isNotNull();
        assertThat(meRes.getBody().username()).isEqualTo("shop_helper_bot");
        assertThat(meRes.getBody().isBot()).isTrue();
        assertThat(meRes.getBody().commands()).hasSize(1);

        // 5. User messages bot first so bot can reply
        messageService.sendPrivateMessage(
                otherUser.getId(),
                new CreatePrivateConversationRequest(created.botUserId()),
                new SendMessageRequest("Hi shop bot", MessageType.TEXT)
        );

        // 6. POST /api/bot-api/sendMessage persists inline buttons metadata & broadcasts over STOMP
        messagingTemplate.clear();
        List<List<InlineKeyboardButtonDto>> buttons = List.of(
                List.of(new InlineKeyboardButtonDto("Option 1", "opt_1"))
        );
        ResponseEntity<MessageResponse> sendRes = botGatewayController.sendMessage(
                validReq,
                created.botToken(),
                new BotSendMessageRequest(otherUser.getId(), "Hello from bot!", buttons)
        );

        assertThat(sendRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        MessageResponse msg = sendRes.getBody();
        assertThat(msg).isNotNull();
        assertThat(msg.senderId()).isEqualTo(created.botUserId());
        assertThat(msg.content()).isEqualTo("Hello from bot!");
        assertThat(msg.metadata()).containsKey("buttons");

        // Reload from DB to verify JSON metadata persistence
        entityManager.flush();
        entityManager.clear();
        Message persisted = messageRepository.findById(msg.id()).orElseThrow();
        assertThat(persisted.getMetadata()).isNotNull().containsKey("buttons");

        // Verify real-time STOMP broadcast to target user
        assertThat(messagingTemplate.userMessages).anySatisfy(sent -> {
            assertThat(sent.user()).isEqualTo(otherUser.getId());
            assertThat(sent.destination()).isEqualTo("/queue/private");
            assertThat(((MessageResponse) sent.payload()).content()).isEqualTo("Hello from bot!");
        });
        assertThat(messagingTemplate.userMessages).anySatisfy(sent -> {
            assertThat(sent.user()).isEqualTo(otherUser.getId());
            assertThat(sent.destination()).isEqualTo("/queue/messages");
        });

        // 6. Disabled bot is rejected with 403 by BotTokenAuthFilter
        botService.updateBotSettings(created.id(), owner,
                new UpdateBotSettingsRequest(null, null, null, null, null, null, false));
        entityManager.flush();
        MockHttpServletRequest disabledReq = new MockHttpServletRequest("GET", "/api/bot-api/getMe");
        disabledReq.addHeader(BotTokenAuthFilter.BOT_TOKEN_HEADER, created.botToken());
        MockHttpServletResponse disabledRes = new MockHttpServletResponse();
        botTokenAuthFilter.doFilter(disabledReq, disabledRes, new MockFilterChain());
        assertThat(disabledRes.getStatus()).isEqualTo(403);

        // 7. Owner can delete bot cleanly even after messages exist
        botService.deleteBot(created.id(), owner);
        entityManager.flush();
        assertThat(botRepository.findById(created.id())).isEmpty();
        assertThat(userRepository.findById(created.botUserId())).isEmpty();
    }

    @Test
    @DisplayName("Gateway rejects unsolicited messages to users who have not messaged the bot or groups bot is not in")
    void rejectsUnsolicitedBotMessages() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Guard Bot", "guard_bot", null));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/bot-api/sendMessage");

        // 1. Unsolicited message to user via User ID rejected
        assertThatThrownBy(() -> botGatewayController.sendMessage(req, created.botToken(),
                new BotSendMessageRequest(otherUser.getId(), "Unsolicited hello", null)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("unsolicited");

        // 2. User messages bot first
        messageService.sendPrivateMessage(otherUser.getId(),
                new CreatePrivateConversationRequest(created.botUserId()),
                new SendMessageRequest("Hello bot", MessageType.TEXT));

        // 3. Now gateway sendMessage succeeds via User ID
        ResponseEntity<MessageResponse> res1 = botGatewayController.sendMessage(req, created.botToken(),
                new BotSendMessageRequest(otherUser.getId(), "Reply to hello", null));
        assertThat(res1.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // 4. Now gateway sendMessage succeeds via Conversation ID
        String convId = res1.getBody().conversationId();
        ResponseEntity<MessageResponse> res2 = botGatewayController.sendMessage(req, created.botToken(),
                new BotSendMessageRequest(convId, "Second reply", null));
        assertThat(res2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    @DisplayName("Only group OWNER/ADMIN can add bot; group bot receives only slash commands and callbackData")
    void groupBotPermissionsAndSlashCommandFiltering() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Group Helper", "group_helper_bot", null));

        // 1. Create group with owner (owner) and member (otherUser)
        org.dr.dto.response.ConversationResponse group = conversationService.createGroupConversation(
                owner.getId(),
                new org.dr.dto.request.CreateGroupConversationRequest("Test Group", "Desc", List.of(otherUser.getId()))
        );

        // Give non-owner/non-admin (otherUser) canAddMembers permission
        conversationService.updateMemberPermissions(
                group.id(), owner.getId(), otherUser.getId(),
                new org.dr.dto.request.UpdateMemberPermissionsRequest(null, null, true, null, null, null, null));

        // 2. Member with canAddMembers=true attempts to add bot to group -> UnauthorizedException because only OWNER/ADMIN can add bots
        assertThatThrownBy(() -> conversationService.addMembers(
                group.id(),
                otherUser.getId(),
                new org.dr.dto.request.AddMembersRequest(List.of(created.botUserId()), null, null)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("Only group owners or admins");

        // 3. Group owner adds bot to group -> succeeds
        conversationService.addMembers(
                group.id(),
                owner.getId(),
                new org.dr.dto.request.AddMembersRequest(List.of(created.botUserId()), null, null));

        publishedBotEvents.clear();

        // 4. Ordinary message in group does NOT trigger event to bot
        messageService.sendMessage(group.id(), owner.getId(), new SendMessageRequest("ordinary chat message", MessageType.TEXT));
        assertThat(publishedBotEvents).isEmpty();

        // 5. Slash command in group DOES trigger event to bot
        messageService.sendMessage(group.id(), owner.getId(), new SendMessageRequest("/help", MessageType.TEXT));
        assertThat(publishedBotEvents).hasSize(1);
        assertThat(publishedBotEvents.get(0).text()).isEqualTo("/help");
    }

    @Test
    @DisplayName("Webhook URL validation blocks HTTP, loopback, private IPs, CGNAT, link-local, and IPv6 unique-local addresses")
    void webhookSsrfProtectionAndIpValidation() {
        // 1. Rejects HTTP scheme
        assertThatThrownBy(() -> org.dr.util.WebhookSecurityValidator.validateWebhookUrl("http://example.com/webhook", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("https://");

        // 2. Rejects loopback, private IPv4, CGNAT, link-local, and IPv6 unique-local
        List<String> blockedUrls = List.of(
                "https://127.0.0.1/hook",
                "https://localhost/hook",
                "https://10.0.0.1/hook",
                "https://172.16.0.1/hook",
                "https://192.168.1.1/hook",
                "https://169.254.169.254/hook",
                "https://100.64.1.1/hook"
        );

        for (String url : blockedUrls) {
            assertThatThrownBy(() -> org.dr.util.WebhookSecurityValidator.validateWebhookUrl(url, false))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        // 3. Helper isRestrictedIp verifies exact IP ranges
        try {
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("127.0.0.1"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("10.0.0.5"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("172.20.0.1"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("192.168.1.100"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("169.254.169.254"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("100.64.0.1"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("fc00::1"))).isTrue();
            assertThat(org.dr.util.WebhookSecurityValidator.isRestrictedIp(java.net.InetAddress.getByName("fd12:3456:789a::1"))).isTrue();
        } catch (java.net.UnknownHostException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("Stores bot tokens as SHA-256 hashes and encrypts webhook secrets with AES-GCM")
    void secretsAtRestHashAndGcmEncryptionTest() {
        // 1. Create bot
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Secret Bot", "secret_bot", "Encrypted secrets test"));

        String rawToken = created.botToken();
        assertThat(rawToken).startsWith("cil_bot_");

        // 2. Verify token is stored as SHA-256 hash in DB, not plaintext
        Bot dbBot = botRepository.findById(created.id()).orElseThrow();
        assertThat(dbBot.getBotTokenHash()).isEqualTo(BotService.hashToken(rawToken));
        assertThat(dbBot.getBotTokenHash()).isNotEqualTo(rawToken);

        // 3. Update webhook secret
        botService.updateBotSettings(created.id(), owner, new UpdateBotSettingsRequest(
                null, null, "https://hooks.example-bot.test/sec", "my-super-secret-passphrase", null, null, true));

        entityManager.flush();
        entityManager.clear();

        // 4. Decrypted value in Entity matches original
        Bot reloadedBot = botRepository.findById(created.id()).orElseThrow();
        assertThat(reloadedBot.getWebhookSecret()).isEqualTo("my-super-secret-passphrase");

        // 5. Raw DB value is Base64 AES-GCM encrypted ciphertext
        String dbSecretValue = (String) entityManager.getEntityManager()
                .createNativeQuery("SELECT webhook_secret FROM bots WHERE id = :id")
                .setParameter("id", created.id())
                .getSingleResult();

        assertThat(dbSecretValue).isNotEqualTo("my-super-secret-passphrase");
        assertThat(dbSecretValue).isNotBlank();

        // 6. getMyBots does NOT reveal raw token
        List<BotResponse> myBots = botService.getMyBots(owner);
        assertThat(myBots).hasSize(1);
        assertThat(myBots.get(0).botToken()).isNull();
    }

    @Test
    @DisplayName("Outbox enqueues webhook, keeps updateId stable across retries, and caps at max 5 attempts with exponential backoff")
    void webhookOutboxRetriesAndStableUpdateId() {
        WebhookOutboxService outboxService = new WebhookOutboxService(
                webhookOutboxRepository, RestClient.builder().build());
        org.springframework.test.util.ReflectionTestUtils.setField(outboxService, "allowInsecureWebhooks", true);

        BotWebhookUpdatePayload payload = BotWebhookUpdatePayload.builder()
                .updateId("msg-uuid-999")
                .message(BotWebhookUpdatePayload.WebhookMessage.builder()
                        .messageId("msg-uuid-999")
                        .chatId("c1")
                        .text("/test")
                        .build())
                .build();

        // 1. Enqueue outbox item
        org.dr.model.WebhookOutbox outbox = outboxService.enqueueWebhook(
                "bot-1", "https://invalid-host-will-fail.test/hook", "secret", payload);

        assertThat(outbox.getId()).isNotBlank();
        assertThat(outbox.getAttempts()).isEqualTo(0);
        assertThat(outbox.getPayload().updateId()).isEqualTo("msg-uuid-999");
        assertThat(outbox.getStatus()).isEqualTo(org.dr.model.WebhookOutbox.OutboxStatus.PENDING);

        // 2. Attempt 1 fails -> attempt = 1, nextRetryAt set with backoff, updateId remains stable
        outboxService.deliverOutboxItem(outbox);
        org.dr.model.WebhookOutbox item1 = webhookOutboxRepository.findById(outbox.getId()).orElseThrow();
        assertThat(item1.getAttempts()).isEqualTo(1);
        assertThat(item1.getStatus()).isEqualTo(org.dr.model.WebhookOutbox.OutboxStatus.PENDING);
        assertThat(item1.getPayload().updateId()).isEqualTo("msg-uuid-999");

        // 3. Retry until max attempts (5) -> status becomes FAILED
        outboxService.deliverOutboxItem(item1); // 2
        outboxService.deliverOutboxItem(item1); // 3
        outboxService.deliverOutboxItem(item1); // 4
        outboxService.deliverOutboxItem(item1); // 5 -> FAILED

        org.dr.model.WebhookOutbox itemFinal = webhookOutboxRepository.findById(outbox.getId()).orElseThrow();
        assertThat(itemFinal.getAttempts()).isEqualTo(5);
        assertThat(itemFinal.getStatus()).isEqualTo(org.dr.model.WebhookOutbox.OutboxStatus.FAILED);
        assertThat(itemFinal.getPayload().updateId()).isEqualTo("msg-uuid-999");

        // 4. Verify exponential backoff calculation
        assertThat(WebhookOutboxService.calculateExponentialBackoff(1)).isEqualTo(java.time.Duration.ofSeconds(5));
        assertThat(WebhookOutboxService.calculateExponentialBackoff(2)).isEqualTo(java.time.Duration.ofSeconds(20));
        assertThat(WebhookOutboxService.calculateExponentialBackoff(3)).isEqualTo(java.time.Duration.ofSeconds(80));
        assertThat(WebhookOutboxService.calculateExponentialBackoff(4)).isEqualTo(java.time.Duration.ofSeconds(320));
    }

    @Test
    @DisplayName("Rejects encrypted messages in private bot chat with BOT_E2EE_UNSUPPORTED exception")
    void rejectsEncryptedMessagesInPrivateBotChat() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("E2EE Test Bot", "e2ee_test_bot", null));

        // User attempts to send encrypted message in private bot conversation -> BOT_E2EE_UNSUPPORTED
        assertThatThrownBy(() -> messageService.sendPrivateMessage(
                otherUser.getId(),
                new CreatePrivateConversationRequest(created.botUserId()),
                new SendMessageRequest("encrypted-content", MessageType.TEXT, true, "X25519-AES-GCM", 1, "iv-1", null, null)))
                .isInstanceOf(org.dr.exception.BotE2eeUnsupportedException.class)
                .hasMessageContaining("Private bot chats do not support end-to-end encryption");
    }

    @Test
    @DisplayName("Parses @mentions in group chat, notifies human members, and triggers bot webhook even when receiveAllGroupMessages=false")
    void groupMentionsNotifyHumansAndTriggerBotWebhook() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Mention Bot", "mention_bot", null));
        botService.updateBotSettings(created.id(), owner,
                new UpdateBotSettingsRequest(null, null, "https://bot.example.com/webhook", "secret-123",
                        null, null, true, null, null, null, null, false));

        org.dr.dto.response.ConversationResponse group = conversationService.createGroupConversation(
                owner.getId(),
                new org.dr.dto.request.CreateGroupConversationRequest(
                        "Mention Group", "Testing @mentions", List.of(otherUser.getId()))
        );
        conversationService.addMembers(
                group.id(),
                owner.getId(),
                new org.dr.dto.request.AddMembersRequest(List.of(created.botUserId()), null, null));
        messagingTemplate.clear();
        publishedBotEvents.clear();

        MessageResponse sent = messageService.sendMessage(
                group.id(),
                owner.getId(),
                new SendMessageRequest(
                        "Hello @" + otherUser.getUsername() + " and @mention_bot please check!",
                        MessageType.TEXT, false, null, null, null, null, null, null, null));

        // 1. MessageResponse includes both resolved mentionedUserIds
        assertThat(sent.mentionedUserIds()).containsExactlyInAnyOrder(otherUser.getId(), created.botUserId());

        // 2. STOMP topic broadcast includes mentionedUserIds
        assertThat(messagingTemplate.topicMessages)
                .anySatisfy(tm -> {
                    assertThat(tm.destination()).isEqualTo("/topic/conversations/" + group.id());
                    assertThat(tm.payload()).isInstanceOf(MessageResponse.class);
                    assertThat(((MessageResponse) tm.payload()).mentionedUserIds())
                            .containsExactlyInAnyOrder(otherUser.getId(), created.botUserId());
                });

        // 3. Mentioned human member receives in-app /queue/notifications MENTION event
        assertThat(messagingTemplate.userMessages)
                .anySatisfy(um -> {
                    assertThat(um.user()).isEqualTo(otherUser.getId());
                    assertThat(um.destination()).isEqualTo("/queue/notifications");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> notif = (Map<String, Object>) um.payload();
                    assertThat(notif.get("type")).isEqualTo("MENTION");
                    assertThat(notif.get("conversationId")).isEqualTo(group.id());
                    assertThat(notif.get("messageId")).isEqualTo(sent.id());
                });

        // 4. Bot event includes isMentioned=true and triggers webhook dispatch even when receiveAllGroupMessages=false
        assertThat(publishedBotEvents).hasSize(1);
        BotIncomingMessageEvent botEvent = publishedBotEvents.get(0);
        assertThat(botEvent.isMentioned()).isTrue();
        assertThat(botEvent.mentionedUserIds()).containsExactlyInAnyOrder(otherUser.getId(), created.botUserId());

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        mockServer.expect(requestTo("https://bot.example.com/webhook"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(BotDispatchService.WEBHOOK_SECRET_HEADER, "secret-123"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"isMentioned\":true")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(created.botUserId())))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        BotDispatchService dispatchService = new BotDispatchService(
                botRepository, messageService, builder.build());
        org.springframework.test.util.ReflectionTestUtils.setField(dispatchService, "allowInsecureWebhooks", true);
        dispatchService.dispatchToBot(botEvent);

        mockServer.verify();
    }

    @Test
    @DisplayName("Restricts privileged bot settings to official bots and supports official bot-to-bot handoff DM")
    void restrictsOfficialBotFeaturesAndSupportsOfficialHandoff() {
        BotResponse userBot = botService.createBot(owner,
                new CreateBotRequest("User Bot", "user_helper_bot", null));

        // 1. Regular user bot cannot enable receiveAllGroupMessages, allowVoice, or allowCalls
        assertThatThrownBy(() -> botService.updateBotSettings(userBot.id(), owner,
                new UpdateBotSettingsRequest(null, null, null, null, null, null, null, null, null, null, null, true)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("official");
        assertThatThrownBy(() -> botService.updateBotSettings(userBot.id(), owner,
                new UpdateBotSettingsRequest(null, null, null, null, null, null, null, null, true, null, null, null)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("official");

        // 2. Two official bots can hand off a user so the target bot sends a warm DM directly
        BotResponse assistance = botService.createBot(owner,
                new CreateBotRequest("Assistance Bot", "assist_official_bot", null));
        BotResponse resume = botService.createBot(owner,
                new CreateBotRequest("Resume Bot", "resume_official_bot", null));
        Bot assistEntity = botRepository.findById(assistance.id()).orElseThrow();
        assistEntity.setOfficial(true);
        botRepository.saveAndFlush(assistEntity);
        Bot resumeEntity = botRepository.findById(resume.id()).orElseThrow();
        resumeEntity.setOfficial(true);
        botRepository.saveAndFlush(resumeEntity);

        // User sends a message to Assistance first
        MessageResponse userMsg = messageService.sendPrivateMessage(
                otherUser.getId(),
                new CreatePrivateConversationRequest(assistance.botUserId()),
                new SendMessageRequest("ជួយធ្វើ CV ឱ្យខ្ញុំបន្តិច", MessageType.TEXT));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/bot-api/handoff");
        ResponseEntity<MessageResponse> handoffRes = botGatewayController.handoffToOfficialBot(
                req,
                assistance.botToken(),
                new BotHandoffRequest(
                        "resume_official_bot",
                        otherUser.getId(),
                        userMsg.conversationId(),
                        "ជួយធ្វើ CV ឱ្យខ្ញុំបន្តិច",
                        null));
        assertThat(handoffRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(handoffRes.getBody()).isNotNull();
        assertThat(handoffRes.getBody().senderId()).isEqualTo(resume.botUserId());
        assertThat(handoffRes.getBody().content()).contains(otherUser.getUsername());

        // 3. Repeated handoff for the same user without user reply does NOT send a duplicate DM
        long beforeCount = messageRepository.count();
        ResponseEntity<MessageResponse> duplicateRes = botGatewayController.handoffToOfficialBot(
                req,
                assistance.botToken(),
                new BotHandoffRequest(
                        "resume_official_bot",
                        otherUser.getId(),
                        userMsg.conversationId(),
                        "ធ្វើ CV ម្ដងទៀត",
                        null));
        assertThat(duplicateRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(messageRepository.count()).isEqualTo(beforeCount);
    }

    @Test
    @DisplayName("Replying to a file or text message includes replyToMessage context in BotIncomingMessageEvent and webhook payload")
    void replyToFileMessageIncludesReplyToMessageContextInWebhook() {
        BotResponse created = botService.createBot(owner,
                new CreateBotRequest("Reply Context Bot", "reply_ctx_bot", null));
        botService.updateBotSettings(created.id(), owner, new UpdateBotSettingsRequest(
                null, null, "https://hooks.example-bot.test/reply", "reply-secret",
                null, null, true));
        entityManager.flush();

        // 1. User sends a FILE message first
        MessageResponse fileMsg = messageService.sendPrivateMessage(
                otherUser.getId(),
                new CreatePrivateConversationRequest(created.botUserId()),
                new SendMessageRequest(
                        "/api/media/stream/4e250787bebf454094065cdd963ae1b1",
                        MessageType.FILE,
                        false,
                        null, null, null,
                        Map.of(
                                "fileName", "cv.pdf",
                                "mimeType", "application/pdf",
                                "fileSize", 1024L
                        ),
                        null));

        publishedBotEvents.clear();

        // 2. User replies to that FILE message with "👍"
        MessageResponse replyMsg = messageService.sendMessage(
                fileMsg.conversationId(),
                otherUser.getId(),
                new SendMessageRequest(
                        "👍",
                        MessageType.TEXT,
                        false,
                        null, null, null, null, null,
                        fileMsg.id()));

        assertThat(publishedBotEvents).hasSize(1);
        BotIncomingMessageEvent event = publishedBotEvents.get(0);
        assertThat(event.replyToMessageId()).isEqualTo(fileMsg.id());
        assertThat(event.replyToSenderId()).isEqualTo(otherUser.getId());
        assertThat(event.replyToMessage()).isNotNull();
        assertThat(event.replyToMessage().messageId()).isEqualTo(fileMsg.id());
        assertThat(event.replyToMessage().senderId()).isEqualTo(otherUser.getId());
        assertThat(event.replyToMessage().senderName()).isEqualTo("bob");
        assertThat(event.replyToMessage().messageType()).isEqualTo("FILE");
        assertThat(event.replyToMessage().fileUrl()).isEqualTo("/api/media/stream/4e250787bebf454094065cdd963ae1b1");
        assertThat(event.replyToMessage().fileName()).isEqualTo("cv.pdf");
        assertThat(event.replyToMessage().mimeType()).isEqualTo("application/pdf");
        assertThat(event.replyToMessage().fileSize()).isEqualTo(1024L);

        // 3. Verify webhook JSON includes message.replyToMessage
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        mockServer.expect(requestTo("https://hooks.example-bot.test/reply"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(BotDispatchService.WEBHOOK_SECRET_HEADER, "reply-secret"))
                .andExpect(jsonPath("$.message.messageId").value(replyMsg.id()))
                .andExpect(jsonPath("$.message.text").value("👍"))
                .andExpect(jsonPath("$.message.replyToMessageId").value(fileMsg.id()))
                .andExpect(jsonPath("$.message.replyToMessage.messageId").value(fileMsg.id()))
                .andExpect(jsonPath("$.message.replyToMessage.messageType").value("FILE"))
                .andExpect(jsonPath("$.message.replyToMessage.fileUrl").value("/api/media/stream/4e250787bebf454094065cdd963ae1b1"))
                .andExpect(jsonPath("$.message.replyToMessage.fileName").value("cv.pdf"))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        BotDispatchService dispatchService = new BotDispatchService(
                botRepository, messageService, builder.build());
        org.springframework.test.util.ReflectionTestUtils.setField(dispatchService, "allowInsecureWebhooks", true);
        dispatchService.dispatchToBot(event);
        mockServer.verify();
    }

    // ── Minimal recording STOMP template (avoids Mockito ByteBuddy agent dependency) ──

    private static class RecordingMessagingTemplate extends SimpMessagingTemplate {
        record TopicMsg(String destination, Object payload) {}
        record UserMsg(String user, String destination, Object payload) {}

        final List<TopicMsg> topicMessages = new ArrayList<>();
        final List<UserMsg> userMessages = new ArrayList<>();

        RecordingMessagingTemplate() {
            super((MessageChannel) (message, timeout) -> true);
        }

        void clear() {
            topicMessages.clear();
            userMessages.clear();
        }

        @Override
        public void convertAndSend(String destination, Object payload) throws MessagingException {
            topicMessages.add(new TopicMsg(destination, payload));
        }

        @Override
        public void convertAndSendToUser(String user, String destination, Object payload) throws MessagingException {
            userMessages.add(new UserMsg(user, destination, payload));
        }
    }
}
