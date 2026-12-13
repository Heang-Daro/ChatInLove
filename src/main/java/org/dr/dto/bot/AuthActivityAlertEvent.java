package org.dr.dto.bot;

import lombok.Builder;

import java.time.Instant;

/**
 * Domain event published after a successful user registration or login
 * (LOCAL or GOOGLE) so an alert bot can notify owners/admins asynchronously.
 * Never carries passwords, JWTs, or refresh tokens.
 */
@Builder
public record AuthActivityAlertEvent(
        EventType eventType,
        String userId,
        String username,
        String email,
        String provider,
        String ipAddress,
        String deviceName,
        String deviceType,
        String deviceSessionId,
        String city,
        String country,
        Instant occurredAt
) {
    public AuthActivityAlertEvent(
            EventType eventType,
            String userId,
            String username,
            String email,
            String provider,
            String ipAddress,
            String deviceName,
            String deviceType,
            String city,
            String country,
            Instant occurredAt) {
        this(eventType, userId, username, email, provider, ipAddress, deviceName, deviceType, null, city, country, occurredAt);
    }
    public enum EventType {
        REGISTER,
        LOGIN
    }
}
