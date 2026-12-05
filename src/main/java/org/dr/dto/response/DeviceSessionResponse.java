package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.DeviceType;

import java.time.Instant;

@Builder
public record DeviceSessionResponse(
        String id,
        String deviceName,
        DeviceType deviceType,
        String ipAddress,
        Double mapX,
        Double mapY,
        String city,
        String country,
        Instant locationUpdatedAt,
        Instant lastActiveAt,
        Instant expiresAt,
        boolean revoked
) {
}
