package org.dr.dto.response;

import lombok.Builder;

@Builder
public record MemberPermissionsResponse(
        boolean canSendMessages,
        boolean canSendMedia,
        boolean canAddMembers,
        boolean canRemoveMembers,
        boolean canEditGroupInfo,
        boolean canStartCalls
) {
}
