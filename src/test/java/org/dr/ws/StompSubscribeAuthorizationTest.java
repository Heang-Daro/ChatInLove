package org.dr.ws;

import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.model.CallSession;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.DeviceSession;
import org.dr.model.GroupCallSession;
import org.dr.model.User;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.DeviceType;
import org.dr.model.enums.MessageType;
import org.dr.model.enums.UserRole;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.dr.service.AuthenticationService;
import org.dr.service.ConversationService;
import org.dr.service.JwtService;
import org.dr.service.MessageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.AbstractSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ws_authz_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-ws-authz-test-secret-key-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.ws.subscribe-authz.mode=enforce",
        "app.ws.presence-topic.allow-all=true"
})
class StompSubscribeAuthorizationTest {

    @Autowired private JwtChannelInterceptor interceptor;
    @Autowired private WebSocketSessionRegistry webSocketSessionRegistry;
    @Autowired @Qualifier("clientInboundChannel") private AbstractSubscribableChannel clientInboundChannel;
    @Autowired @Qualifier("clientOutboundChannel") private AbstractSubscribableChannel clientOutboundChannel;
    @Autowired private UserRepository userRepository;
    @Autowired private DeviceSessionRepository deviceSessionRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository memberRepository;
    @Autowired private CallSessionRepository callSessionRepository;
    @Autowired private GroupCallSessionRepository groupCallSessionRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private ConversationService conversationService;
    @Autowired private MessageService messageService;
    @Autowired private AuthenticationService authenticationService;
    @Autowired private JwtService jwtService;

    private User alice;
    private User bob;
    private User intruder;
    private DeviceSession aliceSession;
    private DeviceSession bobSession;
    private DeviceSession intruderSession;
    private String aliceToken;
    private String bobToken;
    private String intruderToken;
    private Conversation aliceBobConv;

    @BeforeEach
    void setUp() {
        interceptor.setSubscribeAuthzMode("enforce");
        interceptor.setPresenceTopicAllowAll(true);

        callSessionRepository.deleteAll();
        groupCallSessionRepository.deleteAll();
        messageRepository.deleteAll();
        memberRepository.deleteAll();
        conversationRepository.deleteAll();
        deviceSessionRepository.deleteAll();
        userRepository.deleteAll();

        alice = userRepository.save(User.builder()
                .email("alice-ws@test.com").passwordHash("hash").username("AliceWS").role(UserRole.USER).build());
        bob = userRepository.save(User.builder()
                .email("bob-ws@test.com").passwordHash("hash").username("BobWS").role(UserRole.USER).build());
        intruder = userRepository.save(User.builder()
                .email("eve-ws@test.com").passwordHash("hash").username("EveWS").role(UserRole.USER).build());

        aliceSession = saveSession(alice);
        bobSession = saveSession(bob);
        intruderSession = saveSession(intruder);

        aliceToken = jwtService.generateAccessToken(alice.getId(), aliceSession.getId());
        bobToken = jwtService.generateAccessToken(bob.getId(), bobSession.getId());
        intruderToken = jwtService.generateAccessToken(intruder.getId(), intruderSession.getId());

        aliceBobConv = conversationRepository.save(Conversation.builder()
                .type(ConversationType.PRIVATE)
                .privateKey(alice.getId() + "_" + bob.getId())
                .requesterId(alice.getId())
                .status(ConversationStatus.ACCEPTED)
                .build());
        memberRepository.save(ConversationMember.builder()
                .conversation(aliceBobConv).user(alice).role(ConversationMemberRole.MEMBER).build());
        memberRepository.save(ConversationMember.builder()
                .conversation(aliceBobConv).user(bob).role(ConversationMemberRole.MEMBER).build());
    }

    @AfterEach
    void resetInterceptorFlags() {
        interceptor.setSubscribeAuthzMode("enforce");
        interceptor.setPresenceTopicAllowAll(true);
    }

    private DeviceSession saveSession(User user) {
        return deviceSessionRepository.save(DeviceSession.builder()
                .user(user)
                .deviceName("TestDevice")
                .deviceType(DeviceType.ANDROID)
                .userAgent("JUnit-Test-Client/1.0")
                .refreshTokenHash("hash-" + user.getId() + "-" + System.nanoTime())
                .ipAddress("127.0.0.1")
                .expiresAt(Instant.now().plusSeconds(3600))
                .revoked(false)
                .build());
    }

    private Message<byte[]> subscribeFrame(String userId, String sessionId, String subId, String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionId(sessionId);
        accessor.setSubscriptionId(subId);
        accessor.setDestination(destination);
        if (userId != null) {
            accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private Message<byte[]> connectFrame(String sessionId, String jwt) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setSessionId(sessionId);
        accessor.addNativeHeader("Authorization", "Bearer " + jwt);
        accessor.setSessionAttributes(new java.util.HashMap<>());
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private Message<byte[]> disconnectFrame(String sessionId, String userId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.DISCONNECT);
        accessor.setSessionId(sessionId);
        if (userId != null) {
            accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        }
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    @DisplayName("1. Interceptor enforces default-deny rules across conversation, call, presence, and raw queue destinations")
    void interceptorDefaultDenyRules() {
        String convId = aliceBobConv.getId();

        for (String dest : List.of(
                "/topic/conversations/" + convId,
                "/topic/conversations/" + convId + "/typing",
                "/topic/conversations/" + convId + "/read",
                "/topic/conversations/" + convId + "/live-location",
                "/topic/conversations/" + convId + "/call")) {
            interceptor.preSend(subscribeFrame(alice.getId(), "s1", "sub1", dest), clientInboundChannel);
        }

        for (String dest : List.of(
                "/topic/conversations/" + convId,
                "/topic/conversations/" + convId + "/typing",
                "/topic/conversations/" + convId + "/read",
                "/topic/conversations/" + convId + "/live-location",
                "/topic/conversations/" + convId + "/call")) {
            assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub1", dest), clientInboundChannel))
                    .isInstanceOf(MessagingException.class)
                    .hasMessageContaining("Forbidden destination");
        }

        interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-priv", "/user/queue/private"), clientInboundChannel);
        interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-sig", "/user/queue/signal"), clientInboundChannel);

        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-bad", "/queue/signal-" + alice.getId()), clientInboundChannel))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(alice.getId(), "s1", "sub-room", "/topic/room/" + convId), clientInboundChannel))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(alice.getId(), "s1", "sub-unk", "/topic/conversations/" + convId + "/unknown"), clientInboundChannel))
                .isInstanceOf(MessagingException.class);

        CallSession privateCall = callSessionRepository.save(CallSession.builder()
                .callerId(alice.getId()).receiverId(bob.getId())
                .status(CallSessionStatus.RINGING).callType(CallType.AUDIO)
                .expiresAt(Instant.now().plusSeconds(45)).build());
        interceptor.preSend(subscribeFrame(alice.getId(), "s1", "sub-c1", "/topic/call/" + privateCall.getId()), clientInboundChannel);
        interceptor.preSend(subscribeFrame(bob.getId(), "s3", "sub-c2", "/topic/call/" + privateCall.getId()), clientInboundChannel);
        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-c3", "/topic/call/" + privateCall.getId()), clientInboundChannel))
                .isInstanceOf(MessagingException.class);

        GroupCallSession groupCall = groupCallSessionRepository.save(GroupCallSession.builder()
                .conversationId(convId).callerId(alice.getId())
                .status(CallSessionStatus.ACTIVE).callType(CallType.AUDIO).build());
        interceptor.preSend(subscribeFrame(alice.getId(), "s1", "sub-gc1", "/topic/call/" + groupCall.getId()), clientInboundChannel);
        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-gc2", "/topic/call/" + groupCall.getId()), clientInboundChannel))
                .isInstanceOf(MessagingException.class);

        interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-p", "/topic/presence"), clientInboundChannel);
        interceptor.setPresenceTopicAllowAll(false);
        assertThatThrownBy(() -> interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-p2", "/topic/presence"), clientInboundChannel))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("2. PENDING chat request recipient is allowed to subscribe to the conversation topic")
    void pendingChatRequestRecipientCanSubscribe() {
        var pending = conversationService.getOrCreatePrivateConversation(
                alice.getId(), new CreatePrivateConversationRequest(intruder.getId()));
        assertThat(pending.status()).isEqualTo(ConversationStatus.PENDING);

        interceptor.preSend(subscribeFrame(intruder.getId(), "s-pend", "sub-pend", "/topic/conversations/" + pending.id()),
                clientInboundChannel);
    }

    @Test
    @DisplayName("3. Log mode logs unauthorized subscriptions without throwing, while off mode skips authz")
    void logAndOffModes() {
        interceptor.setSubscribeAuthzMode("log");
        interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-log", "/topic/conversations/" + aliceBobConv.getId()),
                clientInboundChannel);

        interceptor.setSubscribeAuthzMode("off");
        interceptor.preSend(subscribeFrame(intruder.getId(), "s2", "sub-off", "/queue/anything"),
                clientInboundChannel);
    }

    @Test
    @DisplayName("4. Full STOMP broker flow: non-member SUBSCRIBE is denied and receives zero frames when member sends message")
    void stompBrokerNonMemberCannotReceiveMessages() throws Exception {
        BlockingQueue<Message<?>> aliceOutbound = new LinkedBlockingQueue<>();
        BlockingQueue<Message<?>> intruderOutbound = new LinkedBlockingQueue<>();

        String aliceWsId = "ws-alice-" + System.nanoTime();
        String intruderWsId = "ws-intruder-" + System.nanoTime();

        MessageHandler captureHandler = msg -> {
            String sid = SimpMessageHeaderAccessor.getSessionId(msg.getHeaders());
            String dest = SimpMessageHeaderAccessor.getDestination(msg.getHeaders());
            if (dest != null && dest.startsWith("/topic/conversations/")) {
                if (aliceWsId.equals(sid)) aliceOutbound.add(msg);
                if (intruderWsId.equals(sid)) intruderOutbound.add(msg);
            }
        };

        clientOutboundChannel.subscribe(captureHandler);
        try {
            // Authenticate CONNECT frames through real clientInboundChannel
            clientInboundChannel.send(connectFrame(aliceWsId, aliceToken));
            clientInboundChannel.send(connectFrame(intruderWsId, intruderToken));

            // Alice subscribes legitimately
            clientInboundChannel.send(subscribeFrame(alice.getId(), aliceWsId, "sub-alice",
                    "/topic/conversations/" + aliceBobConv.getId()));

            // Intruder attempts to subscribe to Alice/Bob's private conversation -> rejected
            assertThatThrownBy(() -> clientInboundChannel.send(
                    subscribeFrame(intruder.getId(), intruderWsId, "sub-eve",
                            "/topic/conversations/" + aliceBobConv.getId())))
                    .isInstanceOf(MessagingException.class)
                    .hasMessageContaining("Forbidden destination");

            // Send a real message from Alice
            messageService.sendMessage(
                    aliceBobConv.getId(),
                    alice.getId(),
                    new SendMessageRequest("ciphertext-secret", MessageType.TEXT, true, "X25519-AES-GCM", 1, "iv-123"));

            Message<?> delivered = aliceOutbound.poll(2, TimeUnit.SECONDS);
            assertThat(delivered).isNotNull();
            assertThat(new String((byte[]) delivered.getPayload())).contains("ciphertext-secret");
            assertThat(intruderOutbound.poll(300, TimeUnit.MILLISECONDS)).isNull();
        } finally {
            clientInboundChannel.send(disconnectFrame(aliceWsId, alice.getId()));
            clientInboundChannel.send(disconnectFrame(intruderWsId, intruder.getId()));
            clientOutboundChannel.unsubscribe(captureHandler);
        }
    }

    @Test
    @DisplayName("5. B8: revoking device session closes bound WebSocket session cleanly")
    void revokingDeviceSessionClosesRegisteredWebSocket() throws Exception {
        String bobWsId = "ws-bob-revoke-" + System.nanoTime();
        WebSocketSession mockSession = Mockito.mock(WebSocketSession.class);
        when(mockSession.getId()).thenReturn(bobWsId);
        when(mockSession.isOpen()).thenReturn(true);

        var decorated = webSocketSessionRegistry.decoratorFactory()
                .decorate(Mockito.mock(WebSocketHandler.class));
        decorated.afterConnectionEstablished(mockSession);

        clientInboundChannel.send(connectFrame(bobWsId, bobToken));

        authenticationService.logout(bob.getId(), bobSession.getId());

        verify(mockSession).close(any(CloseStatus.class));
    }
}
