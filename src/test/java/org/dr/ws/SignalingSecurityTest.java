package org.dr.ws;

import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.UserRole;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.AbstractSubscribableChannel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:signal_security_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-signal-sec-test-secret-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.signal.mode=enforce",
        "app.signal.relay-allowlist=ICE_CANDIDATE,CALL_MUTE,ping",
        "app.signal.key-sync-max-per-minute=5"
})
class SignalingSecurityTest {

    @Autowired private SignalingController signalingController;
    @Autowired @Qualifier("brokerChannel") private AbstractSubscribableChannel brokerChannel;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository memberRepository;
    @Autowired private CallSessionRepository callSessionRepository;
    @Autowired private GroupCallSessionRepository groupCallSessionRepository;
    @Autowired private MessageRepository messageRepository;

    private User alice;
    private User bob;
    private User pendingPeer;
    private User stranger;
    private Conversation acceptedConv;
    private Conversation pendingConv;
    private Conversation groupConv;

    @BeforeEach
    void setUp() {
        signalingController.setSignalMode("enforce");
        signalingController.setRelayAllowlistRaw("ICE_CANDIDATE,CALL_MUTE,ping");
        signalingController.setKeySyncMaxPerMinute(5);

        callSessionRepository.deleteAll();
        groupCallSessionRepository.deleteAll();
        messageRepository.deleteAll();
        memberRepository.deleteAll();
        conversationRepository.deleteAll();
        userRepository.deleteAll();

        alice = userRepository.save(User.builder()
                .email("alice-sig@test.com").passwordHash("hash").username("AliceSig").role(UserRole.USER).build());
        bob = userRepository.save(User.builder()
                .email("bob-sig@test.com").passwordHash("hash").username("BobSig").role(UserRole.USER).build());
        pendingPeer = userRepository.save(User.builder()
                .email("pend-sig@test.com").passwordHash("hash").username("PendSig").role(UserRole.USER).build());
        stranger = userRepository.save(User.builder()
                .email("eve-sig@test.com").passwordHash("hash").username("EveSig").role(UserRole.USER).build());

        acceptedConv = saveConv(ConversationType.PRIVATE, "AliceBob", ConversationStatus.ACCEPTED, List.of(alice, bob));
        pendingConv = saveConv(ConversationType.PRIVATE, "AlicePend", ConversationStatus.PENDING, List.of(alice, pendingPeer));
        groupConv = saveConv(ConversationType.GROUP, "GroupSig", ConversationStatus.ACCEPTED, List.of(alice, bob));
    }

    @AfterEach
    void resetDefaults() {
        signalingController.setSignalMode("enforce");
        signalingController.setKeySyncMaxPerMinute(5);
    }

    private Conversation saveConv(ConversationType type, String name, ConversationStatus status, List<User> users) {
        Conversation conv = conversationRepository.save(Conversation.builder()
                .type(type).name(name).status(status).requesterId(users.get(0).getId()).build());
        for (User u : users) {
            memberRepository.save(ConversationMember.builder()
                    .conversation(conv).user(u).role(ConversationMemberRole.MEMBER).build());
        }
        return conv;
    }

    private List<Message<?>> captureBrokerMessages(Runnable action) {
        List<Message<?>> captured = new ArrayList<>();
        MessageHandler handler = captured::add;
        brokerChannel.subscribe(handler);
        try {
            action.run();
        } finally {
            brokerChannel.unsubscribe(handler);
        }
        return captured;
    }

    @Test
    @DisplayName("1. Server-only signal types (INCOMING_CALL, CANCEL_RINGING, GROUP_CALL_STARTED, etc.) are never relayed by clients")
    void serverOnlyTypesAreNeverRelayedEvenInLogMode() {
        for (String mode : List.of("enforce", "log")) {
            signalingController.setSignalMode(mode);
            for (String forbiddenType : List.of(
                    "INCOMING_CALL", "CANCEL_RINGING", "GROUP_CALL_STARTED", "CALL_SESSION_CREATED", "CALLEE_RINGING")) {
                Map<String, Object> spoof = new HashMap<>();
                spoof.put("type", forbiddenType);
                spoof.put("callerName", "FakeCaller");

                List<Message<?>> sent = captureBrokerMessages(() ->
                        signalingController.relay(bob.getId(), spoof, "ws-1", () -> alice.getId()));
                assertThat(sent).as("type=%s mode=%s must never relay", forbiddenType, mode).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("2. E2EE_KEY_SYNC_REQUEST & BUNDLE only relay to self and rate-limit to 5/minute")
    void keySyncSelfOnlyAndRateLimited() {
        // Cross-user key sync attempt -> dropped
        Map<String, Object> crossUser = new HashMap<>(Map.of("type", "E2EE_KEY_SYNC_REQUEST"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(bob.getId(), crossUser, "ws-1", () -> alice.getId()))).isEmpty();

        // Self key sync: first 5 allowed, 6th dropped
        for (int i = 1; i <= 5; i++) {
            Map<String, Object> selfSync = new HashMap<>(Map.of(
                    "type", (i % 2 == 0) ? "E2EE_KEY_SYNC_BUNDLE" : "E2EE_KEY_SYNC_REQUEST",
                    "seq", i));
            List<Message<?>> delivered = captureBrokerMessages(() ->
                    signalingController.relay(alice.getId(), selfSync, "ws-1", () -> alice.getId()));
            assertThat(delivered).hasSize(1);
        }

        Map<String, Object> overLimit = new HashMap<>(Map.of("type", "E2EE_KEY_SYNC_REQUEST"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(alice.getId(), overLimit, "ws-1", () -> alice.getId()))).isEmpty();
    }

    @Test
    @DisplayName("3. Allowlist and canSignal(ACCEPTED conversation) enforced in enforce mode, dry-run in log mode")
    void allowlistAndCanSignalEnforcement() {
        // Stranger cannot send allowlisted ICE_CANDIDATE in enforce mode
        Map<String, Object> iceToStranger = new HashMap<>(Map.of("type", "ICE_CANDIDATE", "candidate", "x"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(stranger.getId(), iceToStranger, "ws-1", () -> alice.getId()))).isEmpty();

        // Pending conversation peer cannot receive ICE_CANDIDATE in enforce mode
        Map<String, Object> iceToPending = new HashMap<>(Map.of("type", "ICE_CANDIDATE", "candidate", "x"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(pendingPeer.getId(), iceToPending, "ws-1", () -> alice.getId()))).isEmpty();

        // ACCEPTED peer CAN receive allowlisted ICE_CANDIDATE
        Map<String, Object> iceToBob = new HashMap<>(Map.of("type", "ICE_CANDIDATE", "candidate", "c1"));
        List<Message<?>> acceptedDelivered = captureBrokerMessages(() ->
                signalingController.relay(bob.getId(), iceToBob, "ws-1", () -> alice.getId()));
        assertThat(acceptedDelivered).hasSize(1);

        // Unknown arbitrary type rejected even between ACCEPTED peers in enforce mode
        Map<String, Object> unknown = new HashMap<>(Map.of("type", "CUSTOM_UNLISTED_TYPE"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(bob.getId(), unknown, "ws-1", () -> alice.getId()))).isEmpty();

        // Log mode allows unknown relay type for migration safety while logging dry-run warning
        signalingController.setSignalMode("log");
        Map<String, Object> unknownDryRun = new HashMap<>(Map.of("type", "CUSTOM_UNLISTED_TYPE"));
        assertThat(captureBrokerMessages(() ->
                signalingController.relay(bob.getId(), unknownDryRun, "ws-1", () -> alice.getId()))).hasSize(1);
    }

    @Test
    @DisplayName("4. B5: Non-member cannot broadcast group signals or create group call sessions")
    void groupSignalRejectsNonMemberAndAllowsMember() {
        Map<String, Object> intruderSignal = new HashMap<>(Map.of(
                "type", "GROUP_CALL_STARTED",
                "callType", "AUDIO"));
        List<Message<?>> intruderSent = captureBrokerMessages(() ->
                signalingController.broadcastGroupSignal(groupConv.getId(), intruderSignal, "ws-eve", () -> stranger.getId()));

        assertThat(intruderSent).isEmpty();
        assertThat(groupCallSessionRepository.count()).isZero();

        Map<String, Object> memberSignal = new HashMap<>(Map.of(
                "type", "GROUP_CALL_STARTED",
                "callType", "AUDIO"));
        List<Message<?>> memberSent = captureBrokerMessages(() ->
                signalingController.broadcastGroupSignal(groupConv.getId(), memberSignal, "ws-alice", () -> alice.getId()));

        assertThat(memberSent)
                .anyMatch(m -> ("/topic/conversations/" + groupConv.getId() + "/call")
                        .equals(SimpMessageHeaderAccessor.getDestination(m.getHeaders())));
        assertThat(groupCallSessionRepository.count()).isEqualTo(1);
    }
}
