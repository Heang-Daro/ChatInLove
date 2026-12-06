package org.dr.dto.request;

import org.dr.model.enums.ConversationMemberRole;

public record UpdateMemberPermissionsRequest(
        ConversationMemberRole role,
        Boolean canSendMessages,
        Boolean canSendMedia,
        Boolean canAddMembers,
        Boolean canRemoveMembers,
        Boolean canEditGroupInfo,
        Boolean canStartCalls
) {
}
