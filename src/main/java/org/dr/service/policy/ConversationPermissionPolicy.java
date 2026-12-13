package org.dr.service.policy;

import org.dr.dto.response.ConversationPermissionsResponse;
import org.dr.model.Bot;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.enums.MessageType;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Single source of truth for conversation-level permissions, bot capability rules,
 * and chat-request call authorization (SRP / DIP / ISP).
 */
public interface ConversationPermissionPolicy {

    /**
     * Denial payload returned when a call attempt violates conversation or bot permissions.
     */
    record CallPermissionDenial(String reason, String conversationId) {}

    ConversationPermissionsResponse evaluatePermissions(
            Conversation conversation,
            List<ConversationMember> members,
            Map<String, Bot> botsByBotUserId,
            String viewerUserId);

    void assertCanSendMessage(
            Conversation conversation,
            ConversationMember senderMember,
            MessageType messageType,
            List<ConversationMember> members);

    Optional<CallPermissionDenial> checkPrivateCallAllowed(
            String callerId,
            String receiverId,
            String conversationId);

    Optional<CallPermissionDenial> checkGroupCallAllowed(
            String callerId,
            String conversationId);

    void assertBotCanJoinGroup(Bot bot);
}
