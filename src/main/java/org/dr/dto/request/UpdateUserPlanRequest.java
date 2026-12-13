package org.dr.dto.request;

import jakarta.validation.constraints.NotNull;
import org.dr.model.enums.PlanTier;

import java.time.Instant;

/**
 * Admin request to grant or revoke a user's subscription plan ({@link PlanTier}).
 */
public record UpdateUserPlanRequest(
        @NotNull(message = "planTier is required")
        PlanTier planTier,
        Instant planExpiresAt
) {}
