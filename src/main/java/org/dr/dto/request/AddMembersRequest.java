package org.dr.dto.request;

import jakarta.validation.constraints.NotEmpty;
import org.dr.model.enums.ConversationMemberRole;

import java.util.List;

public record AddMembersRequest(
        @NotEmpty(message = "At least one user ID is required")
        List<String> userIds,
        ConversationMemberRole role,
        UpdateMemberPermissionsRequest permissions
) {
}
