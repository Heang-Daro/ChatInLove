package org.dr.service;

import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.DeviceSession;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.DeviceType;
import org.dr.model.enums.MessageType;
import org.dr.model.enums.UserRole;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.dr.ws.SignalingController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:e2ee_enforce_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-e2ee-enforce-test-secret-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.e2ee.enforce=true",
        "app.e2ee.allowed-algorithms=X25519-AES-GCM"
})
@AutoConfigureMockMvc
class E2eeEnforcementIntegrationTest {

    @TestConfiguration
    static class CapturingFcmConfig {
        @Bean
        @Primary
        CapturingFcmService capturingFcmService() {
            return new CapturingFcmService();
        }
    }

    static class CapturingFcmService extends FcmService {
        record CapturedPush(String token, String title, String body, Map<String, String> data) {}
        final List<CapturedPush> pushes = new ArrayList<>();

        @Override
        protected void sendChatMessagePush(String fcmToken, String title, String body, Map<String, String> data) {
            pushes.add(new CapturedPush(fcmToken, title, body, new HashMap<>(data)));
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private MessageService messageService;
    @Autowired private SignalingController signalingController;
    @Autowired private CapturingFcmService capturingFcmService;
    @Autowired private JwtService jwtService;
    @Autowired private UserRepository userRepository;
    @Autowired private DeviceSessionRepository deviceSessionRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository memberRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private GroupCallSessionRepository groupCallSessionRepository;
    @Autowired private PresenceService presenceService;

    private User alice;
    private User bob;
    private User botUser;
    private String aliceToken;
    private Conversation humanConv;
    private Conversation botConv;
    private Conversation groupConv;

    @BeforeEach
    void setUp() {
        capturingFcmService.pushes.clear();
        messageService.setE2eeEnforce(true);
        messageService.setAllowedAlgorithmsRaw("X25519-AES-GCM");

        groupCallSessionRepository.deleteAll();
        messageRepository.deleteAll();
        memberRepository.deleteAll();
        conversationRepository.deleteAll();
        deviceSessionRepository.deleteAll();
        userRepository.deleteAll();

        alice = userRepository.save(User.builder()
                .email("alice-e2ee@test.com").passwordHash("hash")
                .username("Alice_" + "X".repeat(220)) // also exercises UTF-8 FCM cap
                .role(UserRole.USER).build());
        bob = userRepository.save(User.builder()
                .email("bob-e2ee@test.com").passwordHash("hash")
                .username("BobE2ee")
                .fcmToken("fcm-bob-tok-123")
                .role(UserRole.USER).build());
        botUser = userRepository.save(User.builder()
                .email("bot-e2ee@test.com").passwordHash("hash")
                .username("SystemBot").isBot(true).role(UserRole.USER).build());

        presenceService.onDisconnect(bob.getId(), "any-ws");

        DeviceSession aliceSess = deviceSessionRepository.save(DeviceSession.builder()
                .user(alice)
                .deviceName("TestPhone")
                .deviceType(DeviceType.ANDROID)
                .ipAddress("127.0.0.1")
                .userAgent("JUnit/1.0")
                .refreshTokenHash("rt-" + System.nanoTime())
                .expiresAt(Instant.now().plusSeconds(3600))
                .revoked(false)
                .build());
        aliceToken = jwtService.generateAccessToken(alice.getId(), aliceSess.getId());

        humanConv = saveConv(ConversationType.PRIVATE, "Chat", List.of(alice, bob));
        botConv = saveConv(ConversationType.PRIVATE, "BotChat", List.of(alice, botUser));
        groupConv = saveConv(ConversationType.GROUP, "Group_" + "Y".repeat(220), List.of(alice, bob));
    }

    private Conversation saveConv(ConversationType type, String name, List<User> users) {
        Conversation conv = conversationRepository.save(Conversation.builder()
                .type(type)
                .name(name)
                .requesterId(users.get(0).getId())
                .status(ConversationStatus.ACCEPTED)
                .build());
        for (User u : users) {
            memberRepository.save(ConversationMember.builder()
                    .conversation(conv)
                    .user(u)
                    .role(ConversationMemberRole.MEMBER)
                    .build());
        }
        return conv;
    }

    @Test
    @DisplayName("1. Plaintext TEXT, IMAGE, VIDEO and disallowed algorithms return 400 E2EE_REQUIRED in human chats")
    void plaintextAndBadAlgorithmRejectedInHumanChat() throws Exception {
        for (String type : List.of("TEXT", "IMAGE", "VIDEO")) {
            mockMvc.perform(post("/api/conversations/" + humanConv.getId() + "/messages")
                            .header("Authorization", "Bearer " + aliceToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"plaintext-or-aes-key-leak\",\"messageType\":\"" + type + "\",\"isEncrypted\":false}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("E2EE_REQUIRED"));
        }

        // Add bot to group; plaintext in group MUST STILL be rejected with E2EE_REQUIRED
        memberRepository.save(ConversationMember.builder()
                .conversation(groupConv)
                .user(botUser)
                .role(ConversationMemberRole.MEMBER)
                .build());

        mockMvc.perform(post("/api/conversations/" + groupConv.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"plaintext-in-group-with-bot\",\"messageType\":\"TEXT\",\"isEncrypted\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("E2EE_REQUIRED"));

        mockMvc.perform(post("/api/conversations/" + humanConv.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"cipher\",\"messageType\":\"TEXT\",\"isEncrypted\":true,\"encryptionAlgorithm\":\"XOR-PLAIN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("E2EE_REQUIRED"));
    }

    @Test
    @DisplayName("2. Valid E2EE TEXT/IMAGE/VIDEO succeed and redact ciphertext from FCM under 4 KB")
    void validE2eeSucceedsAndRedactsFcmWithinLimit() throws Exception {
        mockMvc.perform(post("/api/conversations/" + humanConv.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"SECRET_CIPHER_BLOB_AESKEY\",\"messageType\":\"IMAGE\",\"isEncrypted\":true,\"encryptionAlgorithm\":\"X25519-AES-GCM\",\"encryptionIv\":\"iv-1\",\"senderKeyVersion\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.isEncrypted").value(true))
                .andExpect(jsonPath("$.encryptionAlgorithm").value("X25519-AES-GCM"));

        mockMvc.perform(post("/api/conversations/" + groupConv.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"SECRET_VIDEO_ENVELOPE\",\"messageType\":\"VIDEO\",\"isEncrypted\":true,\"encryptionAlgorithm\":\"X25519-AES-GCM\",\"encryptionIv\":\"iv-2\",\"senderKeyVersion\":1}"))
                .andExpect(status().isCreated());

        assertThat(capturingFcmService.pushes).hasSize(2);

        var imgPush = capturingFcmService.pushes.get(0);
        assertThat(imgPush.body()).isEqualTo("🔒 New encrypted photo");
        assertThat(imgPush.data().values()).noneMatch(v -> v.contains("SECRET_CIPHER_BLOB_AESKEY"));

        var vidPush = capturingFcmService.pushes.get(1);
        assertThat(vidPush.body()).isEqualTo("🔒 New encrypted video");
        assertThat(vidPush.data().values()).noneMatch(v -> v.contains("SECRET_VIDEO_ENVELOPE"));

        for (var push : capturingFcmService.pushes) {
            int totalBytes = push.title().getBytes(StandardCharsets.UTF_8).length
                    + push.body().getBytes(StandardCharsets.UTF_8).length
                    + push.data().entrySet().stream()
                    .mapToInt(e -> e.getKey().getBytes(StandardCharsets.UTF_8).length
                            + e.getValue().getBytes(StandardCharsets.UTF_8).length)
                    .sum();
            assertThat(totalBytes).isLessThan(4096);
        }
    }

    @Test
    @Transactional
    @DisplayName("3. Bot conversations, sendBotMessage, exempt types, and SignalingController group call CALL message stay allowed")
    void botAndExemptMessageTypesStillWork() throws Exception {
        // User sends plaintext TEXT in a bot conversation -> allowed
        mockMvc.perform(post("/api/conversations/" + botConv.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"/help\",\"messageType\":\"TEXT\",\"isEncrypted\":false}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.isEncrypted").value(false));

        // Bot sends unencrypted reply via sendBotMessage -> allowed
        var botReply = messageService.sendBotMessage(botUser.getId(), botConv.getId(), "Hello from bot!", List.of());
        assertThat(botReply.content()).isEqualTo("Hello from bot!");

        // Exempt non-E2EE types (CALL, SYSTEM, LIVE_LOCATION, FILE, VOICE) in normal human chat -> allowed
        for (String type : List.of("CALL", "SYSTEM", "LIVE_LOCATION", "FILE", "VOICE")) {
            mockMvc.perform(post("/api/conversations/" + humanConv.getId() + "/messages")
                            .header("Authorization", "Bearer " + aliceToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"meta-" + type + "\",\"messageType\":\"" + type + "\",\"isEncrypted\":false}"))
                    .andExpect(status().isCreated());
        }

        // Server-originated GROUP_CALL MessageType.CALL via SignalingController -> persisted normally
        Map<String, Object> groupSignal = new HashMap<>();
        groupSignal.put("type", "GROUP_CALL_STARTED");
        groupSignal.put("callType", "AUDIO");
        signalingController.broadcastGroupSignal(groupConv.getId(), groupSignal, "ws-1", () -> alice.getId());

        List<Message> groupMsgs = messageRepository.findAll().stream()
                .filter(m -> groupConv.getId().equals(m.getConversation().getId()))
                .toList();
        assertThat(groupMsgs).anyMatch(m -> m.getType() == MessageType.CALL && m.getContent().startsWith("GROUP_CALL:"));
    }

    @Test
    @DisplayName("4. B3: Editing an encrypted message without isEncrypted=true or allowed algorithm returns 400 E2EE_REQUIRED even if enforce=false")
    void editEncryptedMessageRejectsDowngradeEvenWhenEnforceDisabled() throws Exception {
        Message encryptedMsg = messageRepository.save(Message.builder()
                .conversation(humanConv)
                .sender(alice)
                .type(MessageType.TEXT)
                .content("orig-cipher")
                .isEncrypted(true)
                .encryptionAlgorithm("X25519-AES-GCM")
                .build());

        messageService.setE2eeEnforce(false);

        mockMvc.perform(put("/api/conversations/messages/" + encryptedMsg.getId())
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"downgraded-plaintext\",\"messageType\":\"TEXT\",\"isEncrypted\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("E2EE_REQUIRED"));

        mockMvc.perform(put("/api/conversations/messages/" + encryptedMsg.getId())
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"new-cipher\",\"messageType\":\"TEXT\",\"isEncrypted\":true,\"encryptionAlgorithm\":\"X25519-AES-GCM\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("new-cipher"))
                .andExpect(jsonPath("$.isEncrypted").value(true));
    }
}
