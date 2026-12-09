package org.dr.ws;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.request.UpdateLiveLocationRequest;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.E2eeRequiredException;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.dr.service.LiveLocationService;
import org.dr.service.MessageService;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import jakarta.validation.Valid;
import java.security.Principal;

@Controller
@RequiredArgsConstructor
@Slf4j
public class ChatSocketController {
    private final MessageService messageService;
    private final LiveLocationService liveLocationService;
    private final UserRepository userRepository;

    /**
     * Handle sending a message to a conversation.
     * Client sends to: /app/chat.send/{conversationId}
     * MessageService broadcasts verbatim to /topic/conversations/{conversationId},
     * /user/queue/private, and /user/queue/conversations for all active members.
     */
    @MessageMapping("/chat.send/{conversationId}")
    public void sendMessage(
            @DestinationVariable String conversationId,
            @Valid @Payload SendMessageRequest request,
            Principal principal) {

        String userId = extractUserId(principal);
        log.debug("Message received from user {} for conversation {}", userId, conversationId);
        messageService.sendMessage(conversationId, userId, request);
    }

    @MessageMapping("/chat.group/{roomId}")
    @SendTo("/topic/room/{roomId}")
    public MessageResponse sendGroup(@DestinationVariable String roomId,
                                     @Valid @Payload SendMessageRequest request,
                                     Principal principal) {
        return messageService.sendMessage(roomId, extractUserId(principal), request);
    }

    @MessageMapping("/chat.private/{recipientId}")
    public void sendPrivate(@DestinationVariable String recipientId,
                            @Valid @Payload SendMessageRequest request,
                            Principal principal) {
        String senderId = extractUserId(principal);
        CreatePrivateConversationRequest recipientReq = new CreatePrivateConversationRequest(recipientId);
        messageService.sendPrivateMessage(senderId, recipientReq, request);
    }

    /**
     * Handle typing notification
     */
    @MessageMapping("/chat.typing/{conversationId}")
    @SendTo("/topic/conversations/{conversationId}/typing")
    public TypingNotification handleTyping(
            @DestinationVariable String conversationId,
            @Payload(required = false) java.util.Map<String, Object> payload,
            Principal principal) {
        
        String userId = extractUserId(principal);
        User user = userRepository.findById(userId).orElse(null);
        
        boolean isTyping = true;
        if (payload != null) {
            if (payload.containsKey("isTyping")) {
                Object val = payload.get("isTyping");
                if (val instanceof Boolean) isTyping = (Boolean) val;
            } else if (payload.containsKey("typing")) {
                Object val = payload.get("typing");
                if (val instanceof Boolean) isTyping = (Boolean) val;
            }
        }
        
        if (user != null) {
            return TypingNotification.builder()
                    .userId(userId)
                    .username(user.getUsername())
                    .conversationId(conversationId)
                    .isTyping(isTyping)
                    .build();
        }
        
        return null;
    }

    /**
     * Handle real-time live location coordinate updates.
     * Client sends to: /app/chat.live-location/{conversationId}
     * Broadcasts to: /topic/conversations/{conversationId}/live-location
     */
    @MessageMapping("/chat.live-location/{conversationId}")
    public void handleLiveLocationUpdate(
            @DestinationVariable String conversationId,
            @Valid @Payload UpdateLiveLocationRequest request,
            Principal principal) {
        String userId = extractUserId(principal);
        if (request.sessionId() == null || request.sessionId().isBlank()) {
            log.debug("[LiveLocation] STOMP update missing sessionId from user {}", userId);
            return;
        }
        try {
            liveLocationService.updateLiveLocation(conversationId, request.sessionId(), userId, request);
        } catch (Exception e) {
            log.debug("[LiveLocation] STOMP update ignored for session {} user {}: {}",
                    request.sessionId(), userId, e.getMessage());
        }
    }

    @MessageExceptionHandler(E2eeRequiredException.class)
    @SendToUser("/queue/errors")
    public java.util.Map<String, String> handleE2eeRequired(E2eeRequiredException ex) {
        log.warn("[WS] Message rejected by E2EE policy: {}", ex.getMessage());
        return java.util.Map.of(
                "error", "E2EE_REQUIRED",
                "message", ex.getMessage() != null ? ex.getMessage() : "Encryption required"
        );
    }

    private String extractUserId(Principal principal) {
        if (principal == null) {
            throw new IllegalStateException("User is not authenticated");
        }
        return principal.getName();
    }

    public static class TypingNotification {
        private String userId;
        private String username;
        private String conversationId;
        private boolean isTyping;

        public TypingNotification(String userId, String username, String conversationId, boolean isTyping) {
            this.userId = userId;
            this.username = username;
            this.conversationId = conversationId;
            this.isTyping = isTyping;
        }

        public static Builder builder() {
            return new Builder();
        }

        public static class Builder {
            private String userId;
            private String username;
            private String conversationId;
            private boolean isTyping;

            public Builder userId(String userId) { this.userId = userId; return this; }
            public Builder username(String username) { this.username = username; return this; }
            public Builder conversationId(String conversationId) { this.conversationId = conversationId; return this; }
            public Builder isTyping(boolean isTyping) { this.isTyping = isTyping; return this; }

            public TypingNotification build() {
                return new TypingNotification(userId, username, conversationId, isTyping);
            }
        }

        public String getUserId() { return userId; }
        public String getUsername() { return username; }
        public String getConversationId() { return conversationId; }

        @JsonProperty("isTyping")
        public boolean isTyping() { return isTyping; }

        @JsonProperty("typing")
        public boolean getTyping() { return isTyping; }
    }
}
