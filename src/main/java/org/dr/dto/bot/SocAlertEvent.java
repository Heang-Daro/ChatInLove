package org.dr.dto.bot;

import lombok.Builder;
import org.dr.model.enums.SecuritySeverity;

import java.time.Instant;

/**
 * Domain event published by {@link org.dr.service.SocSecurityService} whenever a
 * HIGH or CRITICAL threat event is recorded, consumed asynchronously by
 * {@link org.dr.service.SystemSocBotService} to notify admins inside ChatInLove.
 */
@Builder
public record SocAlertEvent(
        String eventType,
        SecuritySeverity severity,
        String ipAddress,
        String email,
        String path,
        String details,
        Instant createdAt
) {}
