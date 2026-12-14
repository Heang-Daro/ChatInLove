package org.dr.dto.billing;

import org.dr.model.enums.PaymentOrderStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentOrderResponse(
        String id,
        String userId,
        String planCode,
        int durationDays,
        BigDecimal amount,
        String currency,
        String provider,
        PaymentOrderStatus status,
        String khqrPayload,
        String khqrMd5,
        String externalTxHash,
        Instant expiresAt,
        Instant paidAt,
        Instant createdAt
) {}
