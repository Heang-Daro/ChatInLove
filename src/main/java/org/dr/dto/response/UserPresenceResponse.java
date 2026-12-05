package org.dr.dto.response;

import java.time.Instant;

public record UserPresenceResponse(
        String userId,
        String username,
        String profileImageUrl,
        boolean online,
        Instant lastSeen // UTC instant; null when online or unknown
) {}
