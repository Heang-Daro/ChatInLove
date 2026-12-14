package org.dr.service;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.BotEntitlementResponse;
import org.dr.exception.QuotaExceededException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.Bot;
import org.dr.model.BotUsageQuota;
import org.dr.model.User;
import org.dr.model.enums.PlanTier;
import org.dr.repository.BotUsageQuotaRepository;
import org.dr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Evaluates user subscription entitlements ({@link PlanTier#FREE} vs {@link PlanTier#PREMIUM})
 * and enforces per-bot monthly usage quotas for free-tier users (SRP).
 */
@Service
@RequiredArgsConstructor
public class BotEntitlementService {

    private static final DateTimeFormatter PERIOD_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM").withZone(ZoneOffset.UTC);

    private final UserRepository userRepository;
    private final BotUsageQuotaRepository quotaRepository;

    @Value("${app.bots.default-free-monthly-limit:3}")
    private int defaultFreeMonthlyLimit = 3;

    public PlanTier resolveEffectivePlan(User user) {
        if (user == null) {
            return PlanTier.FREE;
        }
        if (user.getPlanTier() == PlanTier.PREMIUM
                && (user.getPlanExpiresAt() == null || user.getPlanExpiresAt().isAfter(Instant.now()))) {
            return PlanTier.PREMIUM;
        }
        return PlanTier.FREE;
    }

    @Transactional(readOnly = true)
    public BotEntitlementResponse getEntitlement(Bot bot, String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        PlanTier effectivePlan = resolveEffectivePlan(user);
        String periodKey = currentPeriodKey();
        int used = quotaRepository.findByBotIdAndUserIdAndPeriodKey(bot.getId(), userId, periodKey)
                .map(BotUsageQuota::getUsedCount)
                .orElse(0);

        if (effectivePlan == PlanTier.PREMIUM) {
            return new BotEntitlementResponse(userId, effectivePlan, user.getPlanExpiresAt(), -1, used, -1, true);
        }

        int limit = Math.max(0, defaultFreeMonthlyLimit);
        int remaining = Math.max(0, limit - used);
        return new BotEntitlementResponse(userId, effectivePlan, user.getPlanExpiresAt(), limit, used, remaining, remaining > 0);
    }

    @Transactional
    public BotEntitlementResponse consumeQuota(Bot bot, String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        PlanTier effectivePlan = resolveEffectivePlan(user);
        String periodKey = currentPeriodKey();

        BotUsageQuota quota = quotaRepository.findByBotIdAndUserIdAndPeriodKey(bot.getId(), userId, periodKey)
                .orElseGet(() -> BotUsageQuota.builder()
                        .botId(bot.getId())
                        .userId(userId)
                        .periodKey(periodKey)
                        .usedCount(0)
                        .build());

        if (effectivePlan == PlanTier.FREE) {
            int limit = Math.max(0, defaultFreeMonthlyLimit);
            if (quota.getUsedCount() >= limit) {
                throw new QuotaExceededException(
                        "Free monthly quota reached (" + limit + "/" + limit + "). Upgrade to Premium for unlimited access.");
            }
        }

        quota.setUsedCount(quota.getUsedCount() + 1);
        quota = quotaRepository.save(quota);

        if (effectivePlan == PlanTier.PREMIUM) {
            return new BotEntitlementResponse(
                    userId, effectivePlan, user.getPlanExpiresAt(), -1, quota.getUsedCount(), -1, true);
        }

        int limit = Math.max(0, defaultFreeMonthlyLimit);
        int remaining = Math.max(0, limit - quota.getUsedCount());
        return new BotEntitlementResponse(
                userId, effectivePlan, user.getPlanExpiresAt(), limit, quota.getUsedCount(), remaining, remaining > 0);
    }

    @Transactional
    public User updateUserPlan(String userId, PlanTier planTier, Instant expiresAt) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        user.setPlanTier(planTier != null ? planTier : PlanTier.FREE);
        user.setPlanExpiresAt(user.getPlanTier() == PlanTier.PREMIUM ? expiresAt : null);
        return userRepository.save(user);
    }

    @Transactional
    public void resetMonthlyQuota(String userId) {
        if (!userRepository.existsById(userId)) {
            throw new ResourceNotFoundException("User not found: " + userId);
        }
        quotaRepository.deleteByUserIdAndPeriodKey(userId, currentPeriodKey());
    }

    private static String currentPeriodKey() {
        return PERIOD_FORMATTER.format(Instant.now());
    }
}
