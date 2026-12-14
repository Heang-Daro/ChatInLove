package org.dr.service.billing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.billing.BillingPlanDto;
import org.dr.dto.billing.PaymentOrderResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.PaymentOrder;
import org.dr.model.User;
import org.dr.model.enums.PaymentOrderStatus;
import org.dr.model.enums.PlanTier;
import org.dr.repository.BotRepository;
import org.dr.repository.PaymentOrderRepository;
import org.dr.repository.UserRepository;
import org.dr.service.BotEntitlementService;
import org.dr.service.MessageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Orchestrates Bakong KHQR checkout orders, verification, and idempotent
 * {@link PlanTier#PREMIUM} upgrades (SRP).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BillingService {

    public static final String PROVIDER_BAKONG_KHQR = "BAKONG_KHQR";

    private static final Map<String, BillingPlanDto> PLANS = Map.of(
            "PREMIUM_MONTHLY", new BillingPlanDto(
                    "PREMIUM_MONTHLY",
                    "ChatInLove Premium (Monthly)",
                    new BigDecimal("2.99"),
                    "USD",
                    30,
                    "Unlimited AI Resume PDF generations & all 7 designer templates for 30 days"
            ),
            "PREMIUM_YEARLY", new BillingPlanDto(
                    "PREMIUM_YEARLY",
                    "ChatInLove Premium (Yearly)",
                    new BigDecimal("24.99"),
                    "USD",
                    365,
                    "Unlimited AI Resume PDF generations & all 7 designer templates for 1 year (Save 30%)"
            )
    );

    private final PaymentOrderRepository paymentOrderRepository;
    private final UserRepository userRepository;
    private final BotEntitlementService botEntitlementService;
    private final BakongVerificationClient bakongVerificationClient;
    private final BotRepository botRepository;
    private final MessageService messageService;

    @Value("${app.billing.bakong.account-id:chatinlove@bkrt}")
    private String bakongAccountId;

    @Value("${app.billing.bakong.merchant-name:ChatInLove}")
    private String merchantName;

    @Value("${app.billing.bakong.merchant-city:Phnom Penh}")
    private String merchantCity;

    @Value("${app.billing.order-expiry-minutes:15}")
    private int orderExpiryMinutes;

    public List<BillingPlanDto> getPlans() {
        return List.of(PLANS.get("PREMIUM_MONTHLY"), PLANS.get("PREMIUM_YEARLY"));
    }

    @Transactional
    public PaymentOrderResponse createKhqrCheckout(String userId, String rawPlanCode) {
        String code = rawPlanCode == null ? "" : rawPlanCode.trim().toUpperCase(Locale.ROOT);
        BillingPlanDto plan = PLANS.get(code);
        if (plan == null) {
            throw new IllegalArgumentException("Unknown planCode '" + rawPlanCode + "'. Supported: PREMIUM_MONTHLY, PREMIUM_YEARLY");
        }
        if (!userRepository.existsById(userId)) {
            throw new ResourceNotFoundException("User not found");
        }

        Instant now = Instant.now();
        Instant expiresAt = now.plus(Math.max(5, orderExpiryMinutes), ChronoUnit.MINUTES);
        String billRef = "CIL" + Long.toString(now.toEpochMilli(), 36).toUpperCase(Locale.ROOT);

        KhqrPayloadGenerator.GeneratedKhqr khqr = KhqrPayloadGenerator.generateDynamicKhqr(
                bakongAccountId,
                merchantName,
                merchantCity,
                plan.amount(),
                plan.currency(),
                billRef,
                now,
                expiresAt
        );

        PaymentOrder order = PaymentOrder.builder()
                .userId(userId)
                .planCode(plan.code())
                .durationDays(plan.durationDays())
                .amount(plan.amount())
                .currency(plan.currency())
                .provider(PROVIDER_BAKONG_KHQR)
                .status(PaymentOrderStatus.PENDING)
                .khqrPayload(khqr.payload())
                .khqrMd5(khqr.md5())
                .expiresAt(expiresAt)
                .build();

        order = paymentOrderRepository.save(order);
        return toResponse(order);
    }

    @Transactional(readOnly = true)
    public List<PaymentOrderResponse> getMyOrders(String userId) {
        return paymentOrderRepository.findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public PaymentOrderResponse getOrderForUser(String userId, String orderId) {
        PaymentOrder order = paymentOrderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment order not found"));
        return toResponse(order);
    }

    @Transactional
    public Map<String, Object> verifyOrder(String userId, String orderId) {
        PaymentOrder order = paymentOrderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment order not found"));

        if (order.getStatus() == PaymentOrderStatus.PAID) {
            return Map.of(
                    "order", toResponse(order),
                    "verified", true,
                    "message", "Order is already paid and Premium is active."
            );
        }
        if (order.getStatus() == PaymentOrderStatus.REJECTED || order.getStatus() == PaymentOrderStatus.EXPIRED) {
            return Map.of(
                    "order", toResponse(order),
                    "verified", false,
                    "message", "Order is " + order.getStatus().name()
            );
        }
        if (Instant.now().isAfter(order.getExpiresAt())) {
            order.setStatus(PaymentOrderStatus.EXPIRED);
            order = paymentOrderRepository.save(order);
            return Map.of(
                    "order", toResponse(order),
                    "verified", false,
                    "message", "KHQR code has expired. Please create a new checkout order."
            );
        }

        BakongVerificationClient.VerificationResult result = bakongVerificationClient.checkTransactionByMd5(
                order.getKhqrMd5(), order.getAmount(), order.getCurrency());

        if (result.paid()) {
            order = markOrderPaidAndUpgrade(order, result.externalHash());
            return Map.of(
                    "order", toResponse(order),
                    "verified", true,
                    "message", result.message()
            );
        }

        return Map.of(
                "order", toResponse(order),
                "verified", false,
                "bakongConfigured", result.configured(),
                "message", result.message()
        );
    }

    @Transactional(readOnly = true)
    public Page<PaymentOrderResponse> getOrdersForAdmin(PaymentOrderStatus status, Pageable pageable) {
        Page<PaymentOrder> page = status != null
                ? paymentOrderRepository.findByStatusOrderByCreatedAtDesc(status, pageable)
                : paymentOrderRepository.findAllByOrderByCreatedAtDesc(pageable);
        return page.map(this::toResponse);
    }

    @Transactional
    public PaymentOrderResponse approveOrderByAdmin(String orderId, String externalTxHash) {
        PaymentOrder order = paymentOrderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment order not found"));
        return toResponse(markOrderPaidAndUpgrade(order, externalTxHash));
    }

    @Transactional
    public PaymentOrderResponse rejectOrderByAdmin(String orderId) {
        PaymentOrder order = paymentOrderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment order not found"));
        if (order.getStatus() == PaymentOrderStatus.PAID) {
            throw new IllegalStateException("Cannot reject an already PAID order");
        }
        order.setStatus(PaymentOrderStatus.REJECTED);
        return toResponse(paymentOrderRepository.save(order));
    }

    private PaymentOrder markOrderPaidAndUpgrade(PaymentOrder order, String externalTxHash) {
        if (order.getStatus() == PaymentOrderStatus.PAID) {
            return order;
        }
        Instant now = Instant.now();
        order.setStatus(PaymentOrderStatus.PAID);
        order.setPaidAt(now);
        if (externalTxHash != null && !externalTxHash.isBlank()) {
            order.setExternalTxHash(externalTxHash.trim());
        }
        order = paymentOrderRepository.save(order);

        User user = userRepository.findById(order.getUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Instant baseExpiry = (user.getPlanTier() == PlanTier.PREMIUM
                && user.getPlanExpiresAt() != null
                && user.getPlanExpiresAt().isAfter(now))
                ? user.getPlanExpiresAt()
                : now;
        Instant newExpiry = baseExpiry.plus(order.getDurationDays(), ChronoUnit.DAYS);
        botEntitlementService.updateUserPlan(order.getUserId(), PlanTier.PREMIUM, newExpiry);

        notifyPremiumActivated(order);
        return order;
    }

    private void notifyPremiumActivated(PaymentOrder order) {
        try {
            botRepository.findByIsOfficialTrueWithUser().ifPresent(bot -> {
                if (bot.isActive() && bot.getBotUser() != null) {
                    String msg = "⭐ ChatInLove Premium Activated!\n\n"
                            + "Thank you for your payment (" + order.getAmount() + " " + order.getCurrency() + ").\n"
                            + "Your account is now PREMIUM for " + order.getDurationDays() + " days — enjoy unlimited AI Resume PDFs & all designer templates!";
                    messageService.sendBotMessage(bot.getBotUser().getId(), order.getUserId(), msg, null);
                }
            });
        } catch (Exception e) {
            log.warn("[Billing] Failed to send In Love Premium confirmation to user {}: {}", order.getUserId(), e.getMessage());
        }
    }

    private PaymentOrderResponse toResponse(PaymentOrder o) {
        return new PaymentOrderResponse(
                o.getId(),
                o.getUserId(),
                o.getPlanCode(),
                o.getDurationDays(),
                o.getAmount(),
                o.getCurrency(),
                o.getProvider(),
                o.getStatus(),
                o.getKhqrPayload(),
                o.getKhqrMd5(),
                o.getExternalTxHash(),
                o.getExpiresAt(),
                o.getPaidAt(),
                o.getCreatedAt()
        );
    }
}
