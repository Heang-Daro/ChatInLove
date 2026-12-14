package org.dr.dto.billing;

import java.math.BigDecimal;

public record BillingPlanDto(
        String code,
        String name,
        BigDecimal amount,
        String currency,
        int durationDays,
        String description
) {}
