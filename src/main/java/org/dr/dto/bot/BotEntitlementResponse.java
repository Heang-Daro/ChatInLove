package org.dr.dto.bot;

import org.dr.model.enums.PlanTier;

import java.time.Instant;

/**
 * Entitlement and monthly usage quota snapshot for a user interacting with a bot.
 * {@code monthlyLimit == -1} indicates unlimited usage (e.g., {@code PREMIUM}).
 */
public record BotEntitlementResponse(
        String userId,
        PlanTier plan,
        Instant planExpiresAt,
        int monthlyLimit,
        int usedThisMonth,
        int remainingThisMonth,
        boolean allowed
) {}
