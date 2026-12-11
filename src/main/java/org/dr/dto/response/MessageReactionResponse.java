package org.dr.dto.response;

import lombok.Builder;

@Builder
public record MessageReactionResponse(
        String emoji,
        String userId,
        String username
) {}
