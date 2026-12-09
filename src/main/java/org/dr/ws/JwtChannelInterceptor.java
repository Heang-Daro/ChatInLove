package org.dr.ws;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.GroupCallSession;
import org.dr.model.User;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.JwtService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtChannelInterceptor implements ChannelInterceptor {

    private static final String USER_QUEUE_PREFIX = "/user/queue/";
    private static final String PRESENCE_TOPIC = "/topic/presence";
    private static final Pattern CONVERSATION_TOPIC_PATTERN =
            Pattern.compile("^/topic/conversations/([^/]+)(?:/(typing|read|live-location|call))?$");
    private static final Pattern CALL_TOPIC_PATTERN =
            Pattern.compile("^/topic/call/([^/]+)$");

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final DeviceSessionRepository deviceSessionRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final CallSessionRepository callSessionRepository;
    private final GroupCallSessionRepository groupCallSessionRepository;

    @Autowired(required = false)
    private WebSocketSessionRegistry webSocketSessionRegistry;

    @Value("${app.ws.subscribe-authz.mode:log}")
    private String subscribeAuthzMode = "log";

    @Value("${app.ws.presence-topic.allow-all:true}")
    private boolean presenceTopicAllowAll = true;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) return message;

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            authenticateConnect(accessor);
        } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            authorizeSubscribe(accessor);
        }
        return message;
    }

    /**
     * Authenticate the STOMP CONNECT frame.
     *
     * <p>Browsers cannot attach an Authorization header to the WebSocket
     * handshake, so the token is supplied on the CONNECT frame itself.
     */
    private void authenticateConnect(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessagingException("Missing Authorization header");
        }

        String token = header.substring(7).trim();

        if (!jwtService.isTokenValid(token)) {
            // The client cannot tell "expired" from "garbage", so tell it explicitly:
            // an expired access token should be refreshed, not re-authenticated.
            throw new MessagingException(jwtService.isTokenExpired(token)
                    ? "Access token expired - refresh required"
                    : "Invalid token - login required");
        }

        // A refresh token must never be usable as a bearer token.
        if (!jwtService.isAccessToken(token)) {
            throw new MessagingException("Invalid token - login required");
        }

        String userId = jwtService.extractUserId(token);
        String sessionId = jwtService.extractSessionId(token);

        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            throw new MessagingException("Invalid token - login required");
        }

        // The device session must still be alive; otherwise a revoked or
        // expired session could keep using the socket.
        var session = deviceSessionRepository.findById(sessionId).orElse(null);
        if (session == null || session.isRevoked()) {
            throw new MessagingException("Session revoked - login required");
        }
        if (!session.getExpiresAt().isAfter(Instant.now())) {
            throw new MessagingException("Session expired - login required");
        }

        accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        if (accessor.getSessionAttributes() != null) {
            accessor.getSessionAttributes().put("deviceSessionId", sessionId);
        }
        if (webSocketSessionRegistry != null) {
            webSocketSessionRegistry.bindSession(accessor.getSessionId(), userId, sessionId);
        }
        log.debug("User {} authenticated via WebSocket (deviceSession={})", userId, sessionId);
    }

    /**
     * Default-deny authorization for STOMP SUBSCRIBE destinations.
     */
    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        Principal principal = accessor.getUser();
        if (principal == null || principal.getName() == null || principal.getName().isBlank()) {
            throw new MessagingException("Unauthorized subscription");
        }

        String mode = normalizeMode(subscribeAuthzMode);
        if ("off".equals(mode)) {
            return;
        }

        String userId = principal.getName();
        String destination = accessor.getDestination();
        boolean allowed = isAuthorizedSubscription(userId, destination);

        if (!allowed) {
            if ("enforce".equals(mode)) {
                log.warn("[WS-AUTHZ] Denied SUBSCRIBE user={} destination={}", userId, destination);
                throw new MessagingException("Forbidden destination");
            }
            // Dry-run ("log") mode: observe missing legitimate destinations without breaking clients.
            log.warn("[WS-AUTHZ][DRY-RUN] Would deny SUBSCRIBE user={} destination={}", userId, destination);
        }
    }

    boolean isAuthorizedSubscription(String userId, String destination) {
        if (destination == null || destination.isBlank()) {
            return false;
        }
        if (destination.contains("..") || destination.contains("//")
                || destination.contains("?") || destination.contains("#")) {
            return false;
        }

        // Per-user queues (/user/queue/private, /conversations, /signal, /notifications, /messages).
        // Raw broker /queue/** subscriptions outside /user/queue/** remain forbidden.
        if (destination.startsWith(USER_QUEUE_PREFIX)) {
            return destination.length() > USER_QUEUE_PREFIX.length();
        }

        if (PRESENCE_TOPIC.equals(destination)) {
            // TODO: restrict /topic/presence to conversation peers once client adopts scoped presence
            return presenceTopicAllowAll;
        }

        Matcher convMatcher = CONVERSATION_TOPIC_PATTERN.matcher(destination);
        if (convMatcher.matches()) {
            String conversationId = convMatcher.group(1);
            // Covers ACCEPTED groups/private chats as well as PENDING chat requests for recipient & requester
            return conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(
                    conversationId, userId);
        }

        Matcher callMatcher = CALL_TOPIC_PATTERN.matcher(destination);
        if (callMatcher.matches()) {
            String sessionId = callMatcher.group(1);
            if (callSessionRepository.findByIdForParticipant(sessionId, userId).isPresent()) {
                return true;
            }
            return groupCallSessionRepository.findById(sessionId)
                    .filter(g -> isGroupCallParticipant(g, userId))
                    .isPresent();
        }

        return false;
    }

    private static boolean isGroupCallParticipant(GroupCallSession session, String userId) {
        return userId.equals(session.getCallerId())
                || (session.getActiveParticipantIds() != null && session.getActiveParticipantIds().contains(userId));
    }

    private static String normalizeMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "log";
        }
        String normalized = rawMode.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "off", "log", "enforce" -> normalized;
            default -> "log";
        };
    }

    void setSubscribeAuthzMode(String subscribeAuthzMode) {
        this.subscribeAuthzMode = subscribeAuthzMode;
    }

    void setPresenceTopicAllowAll(boolean presenceTopicAllowAll) {
        this.presenceTopicAllowAll = presenceTopicAllowAll;
    }
}
