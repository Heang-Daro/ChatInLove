package org.dr.ws;

import org.dr.controller.PublicUserController;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.UserRole;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.FcmService;
import org.dr.service.PresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SignalingFcmAndRenegotiateTest {

    @TestConfiguration
    static class RecordingFcmConfig {
        @Bean
        @Primary
        RecordingFcmService recordingFcmService() {
            return new RecordingFcmService();
        }
    }

    static class RecordingFcmService extends FcmService {
        record CallPush(String token, Map<String, String> data) {}
        final List<CallPush> pushes = new ArrayList<>();

        @Override
        public boolean sendHighPriorityDataPush(String fcmToken, Map<String, String> data) {
            if (fcmToken != null && !fcmToken.isBlank()) {
                pushes.add(new CallPush(fcmToken, new HashMap<>(data)));
                return true;
            }
            return false;
        }
    }

    @Autowired private SignalingController signalingController;
    @Autowired private PublicUserController publicUserController;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private CallSessionRepository callSessionRepository;
    @Autowired private GroupCallSessionRepository groupCallSessionRepository;
    @Autowired private PresenceService presenceService;
    @Autowired private RecordingFcmService recordingFcmService;

    private User caller;
    private User receiver;

    @BeforeEach
    void setUp() {
        recordingFcmService.pushes.clear();
        callSessionRepository.deleteAll();
        groupCallSessionRepository.deleteAll();

        caller = userRepository.save(User.builder()
                .email("alice-" + System.nanoTime() + "@test.com")
                .passwordHash("hash")
                .username("Alice")
                .profileImageUrl("https://cdn.example.com/alice.jpg")
                .role(UserRole.USER)
                .build());

        receiver = userRepository.save(User.builder()
                .email("bob-" + System.nanoTime() + "@test.com")
                .passwordHash("hash")
                .username("Bob")
                .fcmToken("fcm-bob-123")
                .role(UserRole.USER)
                .build());

        presenceService.onDisconnect(caller.getId(), "ws-test-caller");
        presenceService.onDisconnect(receiver.getId(), "ws-test-receiver");
    }

    @Test
    void offlinePrivateCallOfferSendsDataOnlyFcmWithAllFields() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("type", "CALL_OFFER");
        payload.put("callType", "VIDEO");
        payload.put("conversationId", "conv-1");
        payload.put("sdp", Map.of("type", "offer", "sdp", "v=0\r\n"));

        signalingController.relay(receiver.getId(), payload, "ws-1", () -> caller.getId());

        assertThat(recordingFcmService.pushes).hasSize(1);
        var push = recordingFcmService.pushes.get(0);
        assertThat(push.token()).isEqualTo("fcm-bob-123");
        assertThat(push.data())
                .containsEntry("type", "INCOMING_CALL")
                .containsEntry("conversationId", "conv-1")
                .containsEntry("fromUserId", caller.getId())
                .containsEntry("callerUserId", caller.getId())
                .containsEntry("callerName", "Alice")
                .containsEntry("callType", "VIDEO")
                .containsEntry("isGroup", "false")
                .containsEntry("avatar", "https://cdn.example.com/alice.jpg")
                .containsKey("callSessionId")
                .containsKey("callId");
        assertThat(push.data().get("sdp")).contains("\"type\":\"offer\"");
        assertThat(push.data().get("callSessionId")).isNotBlank().isEqualTo(push.data().get("callId"));
    }

    @Test
    void onlinePrivateCallOfferDoesNotSendFcm() {
        presenceService.onConnect(receiver.getId(), "ws-receiver-online");
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("type", "CALL_OFFER");
            payload.put("callType", "AUDIO");
            payload.put("conversationId", "conv-1");
            payload.put("sdp", "v=0");

            signalingController.relay(receiver.getId(), payload, "ws-1", () -> caller.getId());

            assertThat(recordingFcmService.pushes).isEmpty();
        } finally {
            presenceService.onDisconnect(receiver.getId(), "ws-receiver-online");
        }
    }

    @Test
    void offlineGroupCallStartedSendsFcmOnlyToOfflineMembers() {
        User onlineMember = userRepository.save(User.builder()
                .email("carol-" + System.nanoTime() + "@test.com")
                .passwordHash("hash")
                .username("Carol")
                .fcmToken("fcm-carol-456")
                .role(UserRole.USER)
                .build());

        Conversation conv = Conversation.builder()
                .type(ConversationType.GROUP)
                .name("Family Chat")
                .members(new ArrayList<>())
                .build();
        conv.getMembers().add(ConversationMember.builder()
                .conversation(conv).user(caller).role(ConversationMemberRole.OWNER).build());
        conv.getMembers().add(ConversationMember.builder()
                .conversation(conv).user(receiver).role(ConversationMemberRole.MEMBER).build());
        conv.getMembers().add(ConversationMember.builder()
                .conversation(conv).user(onlineMember).role(ConversationMemberRole.MEMBER).build());
        conv = conversationRepository.save(conv);

        presenceService.onConnect(onlineMember.getId(), "ws-carol-online");
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("type", "GROUP_CALL_STARTED");
            payload.put("callType", "AUDIO");

            signalingController.broadcastGroupSignal(conv.getId(), payload, "ws-1", () -> caller.getId());

            assertThat(recordingFcmService.pushes).hasSize(1);
            var push = recordingFcmService.pushes.get(0);
            assertThat(push.token()).isEqualTo("fcm-bob-123");
            assertThat(push.data())
                    .containsEntry("type", "GROUP_CALL_STARTED")
                    .containsEntry("conversationId", conv.getId())
                    .containsEntry("fromUserId", caller.getId())
                    .containsEntry("callerUserId", caller.getId())
                    .containsEntry("callerName", "Alice")
                    .containsEntry("groupName", "Family Chat")
                    .containsEntry("callType", "AUDIO")
                    .containsEntry("isGroup", "true")
                    .containsEntry("avatar", "https://cdn.example.com/alice.jpg");
        } finally {
            presenceService.onDisconnect(onlineMember.getId(), "ws-carol-online");
        }
    }

    @Test
    void callerCancelBeforeAnswerSendsCallEndedFcmToOfflinePeer() {
        Map<String, Object> offer = new HashMap<>();
        offer.put("type", "CALL_OFFER");
        offer.put("callType", "AUDIO");
        offer.put("conversationId", "conv-cancel");
        offer.put("sdp", "v=0");

        signalingController.relay(receiver.getId(), offer, "ws-1", () -> caller.getId());
        String sessionId = offer.get("callSessionId").toString();
        recordingFcmService.pushes.clear();

        Map<String, Object> cancel = new HashMap<>();
        cancel.put("type", "CALL_CANCEL");
        cancel.put("callSessionId", sessionId);
        cancel.put("conversationId", "conv-cancel");

        signalingController.relay(receiver.getId(), cancel, "ws-1", () -> caller.getId());

        assertThat(recordingFcmService.pushes).hasSize(1);
        assertThat(recordingFcmService.pushes.get(0).token()).isEqualTo("fcm-bob-123");
        assertThat(recordingFcmService.pushes.get(0).data())
                .containsEntry("type", "CALL_CANCELLED")
                .containsEntry("callSessionId", sessionId)
                .containsEntry("callId", sessionId)
                .containsEntry("conversationId", "conv-cancel")
                .containsEntry("fromUserId", caller.getId());
    }

    @Test
    void callRenegotiateDoesNotCreateCallSessionOrFailWhenInCall() {
        // First start a call so caller is busy
        Map<String, Object> offer = new HashMap<>();
        offer.put("type", "CALL_OFFER");
        offer.put("callType", "AUDIO");
        offer.put("conversationId", "conv-reneg");
        offer.put("sdp", "v=0");
        signalingController.relay(receiver.getId(), offer, "ws-1", () -> caller.getId());
        long countAfterOffer = callSessionRepository.count();

        // Now send CALL_RENEGOTIATE with isRingRetry=true from another device
        Map<String, Object> renegotiate = new HashMap<>();
        renegotiate.put("type", "CALL_RENEGOTIATE");
        renegotiate.put("isRingRetry", true);
        renegotiate.put("callSessionId", offer.get("callSessionId"));
        renegotiate.put("sdp", Map.of("type", "offer", "sdp", "v=0-retry"));

        signalingController.relay(receiver.getId(), renegotiate, "ws-other-device", () -> caller.getId());

        assertThat(callSessionRepository.count()).isEqualTo(countAfterOffer);
        assertThat(renegotiate).containsEntry("fromUserId", caller.getId());
    }

    @Test
    void pushTokenEndpointSavesFcmAndVoipTokens() {
        ResponseEntity<Void> response = publicUserController.updateFcmToken(
                caller,
                null,
                Map.of("fcmToken", " fcm-tok ", "voipToken", " voip-tok ")
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        User saved = userRepository.findById(caller.getId()).orElseThrow();
        assertThat(saved.getFcmToken()).isEqualTo("fcm-tok");
        assertThat(saved.getVoipToken()).isEqualTo("voip-tok");
    }
}
