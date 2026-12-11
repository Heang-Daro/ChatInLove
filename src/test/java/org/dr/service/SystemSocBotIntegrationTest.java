package org.dr.service;

import org.dr.dto.bot.BotIncomingMessageEvent;
import org.dr.dto.bot.BotResponse;
import org.dr.dto.bot.CreateBotRequest;
import org.dr.dto.bot.SocAlertEvent;
import org.dr.dto.response.MessageResponse;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.SecuritySeverity;
import org.dr.model.enums.UserRole;
import org.dr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import(ConversationService.class)
class SystemSocBotIntegrationTest {

    @Autowired private BotRepository botRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository conversationMemberRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private CallSessionRepository callSessionRepository;
    @Autowired private GroupCallSessionRepository groupCallSessionRepository;
    @Autowired private LiveLocationSessionRepository liveLocationSessionRepository;
    @Autowired private SecurityEventRepository securityEventRepository;
    @Autowired private BlockedIpRepository blockedIpRepository;
    @Autowired private ConversationService conversationService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TestEntityManager entityManager;

    private RecordingTemplate messagingTemplate;
    private List<SocAlertEvent> capturedSocAlerts;
    private BotService botService;
    private SocSecurityService socSecurityService;
    private SystemSocBotService systemSocBotService;
    private BotDispatchService botDispatchService;

    private User adminUser;
    private User regularUser;
    private Bot systemBot;

    @BeforeEach
    void setUp() {
        messagingTemplate = new RecordingTemplate();
        capturedSocAlerts = new ArrayList<>();
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof SocAlertEvent alert) {
                capturedSocAlerts.add(alert);
            }
        };

        botService = new BotService(
                botRepository, userRepository, conversationRepository,
                conversationMemberRepository, messageRepository,
                new BCryptPasswordEncoder(4)
        );
        PresenceService presenceService = new PresenceService(messagingTemplate);
        MessageService messageService = new MessageService(
                messageRepository, conversationRepository, conversationService,
                conversationMemberRepository, userRepository, messagingTemplate,
                new StorageUrlService(), presenceService, new FcmService(), publisher
        );
        socSecurityService = new SocSecurityService(
                securityEventRepository, blockedIpRepository, userRepository,
                transactionManager, publisher
        );
        systemSocBotService = new SystemSocBotService(
                botRepository, userRepository, conversationRepository,
                messageRepository, callSessionRepository, groupCallSessionRepository,
                liveLocationSessionRepository, presenceService, socSecurityService,
                messageService
        );
        botDispatchService = new BotDispatchService(
                botRepository, messageService, RestClient.builder().build(), systemSocBotService
        );

        adminUser = entityManager.persist(User.builder()
                .username("admin_daro")
                .email("admin@chatinlove.test")
                .passwordHash("hash")
                .role(UserRole.ADMIN)
                .isBot(false)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        regularUser = entityManager.persist(User.builder()
                .username("normal_bob")
                .email("bob@chatinlove.test")
                .passwordHash("hash")
                .role(UserRole.USER)
                .isBot(false)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();

        User botUser = entityManager.persist(User.builder()
                .username("system_bot")
                .email("system_bot@bot.chatinlove.local")
                .passwordHash("hash")
                .role(UserRole.USER)
                .authProvider("BOT")
                .isBot(true)
                .ownerId(adminUser.getId())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        systemBot = entityManager.persist(Bot.builder()
                .botUser(botUser)
                .name("System Bot")
                .description("Admin SOC Bot")
                .botTokenHash(BotService.hashToken("cil_bot_systemtoken123"))
                .commands(new ArrayList<>())
                .autoReplyRules(new ArrayList<>())
                .isActive(true)
                .isSystem(true)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();
    }

    @Test
    @DisplayName("Pushes real-time SOC alerts to admins with inline buttons and throttles duplicate floods")
    void pushesSocAlertsToAdminsAndThrottlesDuplicates() {
        SocAlertEvent alert = SocAlertEvent.builder()
                .eventType("IP_AUTO_BANNED")
                .severity(SecuritySeverity.CRITICAL)
                .ipAddress("27.109.114.52")
                .email("spam@example.com")
                .path("/api/auth/register")
                .details("Auto-banned after 10 SPAM_REGISTRATION_BLOCKED violations")
                .createdAt(Instant.now())
                .build();

        messagingTemplate.clear();
        systemSocBotService.pushSocAlertToAdmins(alert);

        // Delivered to adminUser with inline action buttons, never to regularUser
        assertThat(messagingTemplate.userMessages)
                .filteredOn(m -> m.destination().equals("/queue/messages"))
                .hasSize(1)
                .allSatisfy(m -> {
                    assertThat(m.user()).isEqualTo(adminUser.getId());
                    MessageResponse res = (MessageResponse) m.payload();
                    assertThat(res.content()).contains("SOC ALERT [CRITICAL]", "IP_AUTO_BANNED", "27.109.114.52");
                    assertThat(res.metadata()).containsKey("buttons");
                });

        // Second identical alert within 60s cooldown is throttled
        messagingTemplate.clear();
        systemSocBotService.pushSocAlertToAdmins(alert);
        assertThat(messagingTemplate.userMessages).isEmpty();
    }

    @Test
    @DisplayName("Blocks non-admins and executes admin /status, /ban, and soc_unban callback commands")
    void adminOnlyInteractiveSocCommands() {
        // 1. Non-admin is denied
        messagingTemplate.clear();
        botDispatchService.dispatchToBot(BotIncomingMessageEvent.builder()
                .messageId("m1")
                .conversationId("c1")
                .conversationType(ConversationType.PRIVATE)
                .botUserId(systemBot.getBotUser().getId())
                .senderId(regularUser.getId())
                .senderName(regularUser.getUsername())
                .text("/status")
                .sentAt(Instant.now())
                .build());

        assertThat(messagingTemplate.userMessages)
                .filteredOn(m -> m.user().equals(regularUser.getId()) && m.destination().equals("/queue/messages"))
                .hasSize(1)
                .allSatisfy(m -> assertThat(((MessageResponse) m.payload()).content()).contains("Admin access only"));

        // 2. Admin /status returns live metrics
        messagingTemplate.clear();
        botDispatchService.dispatchToBot(BotIncomingMessageEvent.builder()
                .messageId("m2")
                .conversationId("c2")
                .conversationType(ConversationType.PRIVATE)
                .botUserId(systemBot.getBotUser().getId())
                .senderId(adminUser.getId())
                .senderName(adminUser.getUsername())
                .text("/status")
                .sentAt(Instant.now())
                .build());

        assertThat(messagingTemplate.userMessages)
                .filteredOn(m -> m.user().equals(adminUser.getId()) && m.destination().equals("/queue/messages"))
                .hasSize(1)
                .allSatisfy(m -> {
                    MessageResponse res = (MessageResponse) m.payload();
                    assertThat(res.content()).contains("Server Status Snapshot", "SOC Alerts (24h)", "Active Banned IPs");
                    assertThat(res.metadata()).containsKey("buttons");
                });

        // 3. Admin /ban 203.0.113.55 12 bans IP in SocSecurityService
        messagingTemplate.clear();
        botDispatchService.dispatchToBot(BotIncomingMessageEvent.builder()
                .messageId("m3")
                .conversationId("c2")
                .conversationType(ConversationType.PRIVATE)
                .botUserId(systemBot.getBotUser().getId())
                .senderId(adminUser.getId())
                .senderName(adminUser.getUsername())
                .text("/ban 203.0.113.55 12")
                .sentAt(Instant.now())
                .build());

        assertThat(socSecurityService.isIpBlocked("203.0.113.55")).isTrue();
        assertThat(capturedSocAlerts).anyMatch(a -> "IP_MANUALLY_BANNED".equals(a.eventType()));

        // 4. Admin taps inline callback button soc_unban:203.0.113.55
        messagingTemplate.clear();
        botDispatchService.dispatchToBot(BotIncomingMessageEvent.builder()
                .messageId("m4")
                .conversationId("c2")
                .conversationType(ConversationType.PRIVATE)
                .botUserId(systemBot.getBotUser().getId())
                .senderId(adminUser.getId())
                .senderName(adminUser.getUsername())
                .text("Undo")
                .callbackData("soc_unban:203.0.113.55")
                .sentAt(Instant.now())
                .build());

        assertThat(socSecurityService.isIpBlocked("203.0.113.55")).isFalse();
        assertThat(messagingTemplate.userMessages)
                .filteredOn(m -> m.user().equals(adminUser.getId()) && m.destination().equals("/queue/messages"))
                .anySatisfy(m -> assertThat(((MessageResponse) m.payload()).content()).contains("Unbanned IP 203.0.113.55"));
    }

    @Test
    @DisplayName("Rejects adding system bot to group conversations and stays silent in existing groups")
    void rejectsAddingSystemBotToGroupAndStaysSilentInGroup() {
        // 1. Attempt to add system bot in addMembers -> rejected
        org.dr.dto.response.ConversationResponse group = conversationService.createGroupConversation(
                adminUser.getId(),
                new org.dr.dto.request.CreateGroupConversationRequest("SOC Admin Group", "Desc", List.of(regularUser.getId()))
        );

        assertThatThrownBy(() -> conversationService.addMembers(
                group.id(),
                adminUser.getId(),
                new org.dr.dto.request.AddMembersRequest(List.of(systemBot.getBotUser().getId()), null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("System bot cannot be added to group conversations");

        // 2. Attempt to add system bot during group creation -> rejected
        assertThatThrownBy(() -> conversationService.createGroupConversation(
                adminUser.getId(),
                new org.dr.dto.request.CreateGroupConversationRequest("New SOC Group", "Desc", List.of(systemBot.getBotUser().getId()))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("System bot cannot be added to group conversations");

        // 3. System bot stays completely silent if dispatched a group message
        messagingTemplate.clear();
        botDispatchService.dispatchToBot(BotIncomingMessageEvent.builder()
                .messageId("m10")
                .conversationId(group.id())
                .conversationType(ConversationType.GROUP)
                .botUserId(systemBot.getBotUser().getId())
                .senderId(adminUser.getId())
                .senderName(adminUser.getUsername())
                .text("/status")
                .sentAt(Instant.now())
                .build());

        assertThat(messagingTemplate.userMessages).isEmpty();
    }

    private static class RecordingTemplate extends SimpMessagingTemplate {
        record UserMsg(String user, String destination, Object payload) {}
        final List<UserMsg> userMessages = new ArrayList<>();

        RecordingTemplate() {
            super((MessageChannel) (message, timeout) -> true);
        }

        void clear() {
            userMessages.clear();
        }

        @Override
        public void convertAndSend(String destination, Object payload) throws MessagingException {}

        @Override
        public void convertAndSendToUser(String user, String destination, Object payload) throws MessagingException {
            userMessages.add(new UserMsg(user, destination, payload));
        }
    }
}
