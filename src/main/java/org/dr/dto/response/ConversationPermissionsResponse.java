package org.dr.dto.response;

import lombok.Builder;

/**
 * Effective capabilities/permissions for the current user in a conversation,
 * combining member-level permissions and any bot member's capability flags.
 */
@Builder
public record ConversationPermissionsResponse(
        boolean canSendMessages,
        boolean canSendFiles,
        boolean canSendVoice,
        boolean canStartCalls,
        boolean isBotConversation,
        boolean isOfficial
) {
    public ConversationPermissionsResponse(
            boolean canSendMessages,
            boolean canSendFiles,
            boolean canSendVoice,
            boolean canStartCalls,
            boolean isBotConversation) {
        this(canSendMessages, canSendFiles, canSendVoice, canStartCalls, isBotConversation, false);
    }
}
