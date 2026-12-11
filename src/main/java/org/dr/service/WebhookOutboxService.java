package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.BotWebhookUpdatePayload;
import org.dr.model.WebhookOutbox;
import org.dr.repository.WebhookOutboxRepository;
import org.dr.util.WebhookSecurityValidator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class WebhookOutboxService {

    public static final String WEBHOOK_SECRET_HEADER = "X-Bot-Webhook-Secret";

    private final WebhookOutboxRepository outboxRepository;
    @Qualifier(BotPlatformConfig.BOT_WEBHOOK_REST_CLIENT)
    private final RestClient webhookRestClient;

    @Value("${app.bots.allow-insecure-webhooks:false}")
    private boolean allowInsecureWebhooks;

    @Transactional
    public WebhookOutbox enqueueWebhook(String botId, String webhookUrl, String webhookSecret, BotWebhookUpdatePayload payload) {
        WebhookOutbox outbox = WebhookOutbox.builder()
                .botId(botId)
                .webhookUrl(webhookUrl)
                .webhookSecret(webhookSecret)
                .payload(payload)
                .attempts(0)
                .maxAttempts(5)
                .nextRetryAt(Instant.now())
                .status(WebhookOutbox.OutboxStatus.PENDING)
                .build();
        return outboxRepository.save(outbox);
    }

    @Transactional
    public boolean deliverOutboxItem(WebhookOutbox outbox) {
        if (outbox == null || outbox.getStatus() != WebhookOutbox.OutboxStatus.PENDING) {
            return false;
        }

        String webhookUrl = outbox.getWebhookUrl();
        try {
            WebhookSecurityValidator.validateWebhookUrl(webhookUrl, allowInsecureWebhooks);
        } catch (Exception e) {
            log.warn("[WebhookOutbox] Outbox item {} blocked due to invalid webhookUrl ({}): {}",
                    outbox.getId(), webhookUrl, e.getMessage());
            outbox.setAttempts(outbox.getAttempts() + 1);
            outbox.setStatus(WebhookOutbox.OutboxStatus.FAILED);
            outbox.setLastError(e.getMessage());
            outboxRepository.save(outbox);
            return false;
        }

        try {
            RestClient.RequestBodySpec req = webhookRestClient
                    .post()
                    .uri(webhookUrl)
                    .contentType(MediaType.APPLICATION_JSON);

            if (outbox.getWebhookSecret() != null && !outbox.getWebhookSecret().isBlank()) {
                req = req.header(WEBHOOK_SECRET_HEADER, outbox.getWebhookSecret());
            }

            req.body(outbox.getPayload()).retrieve().toBodilessEntity();

            outbox.setStatus(WebhookOutbox.OutboxStatus.DELIVERED);
            outbox.setLastError(null);
            outboxRepository.save(outbox);
            log.debug("[WebhookOutbox] Delivered update {} to bot {}", outbox.getPayload().updateId(), outbox.getBotId());
            return true;
        } catch (Exception e) {
            int newAttempts = outbox.getAttempts() + 1;
            outbox.setAttempts(newAttempts);
            outbox.setLastError(e.getMessage());

            if (newAttempts >= outbox.getMaxAttempts()) {
                outbox.setStatus(WebhookOutbox.OutboxStatus.FAILED);
                log.warn("[WebhookOutbox] Max retries ({}) reached for outbox item {}. Marked as FAILED.",
                        outbox.getMaxAttempts(), outbox.getId());
            } else {
                Duration backoff = calculateExponentialBackoff(newAttempts);
                outbox.setNextRetryAt(Instant.now().plus(backoff));
                log.warn("[WebhookOutbox] Attempt {}/{} failed for item {}. Next retry in {}s: {}",
                        newAttempts, outbox.getMaxAttempts(), outbox.getId(), backoff.getSeconds(), e.getMessage());
            }
            outboxRepository.save(outbox);
            return false;
        }
    }

    @Scheduled(fixedDelay = 3000)
    public void processPendingOutboxRetries() {
        Instant now = Instant.now();
        List<WebhookOutbox> pending;
        try {
            pending = outboxRepository.lockAndFetchPendingNative(now, 20);
        } catch (Exception e) {
            // Fallback for non-Postgres environments (e.g. H2 test)
            pending = outboxRepository.findPendingForRetryJpa(now, WebhookOutbox.OutboxStatus.PENDING, PageRequest.of(0, 20));
        }

        for (WebhookOutbox item : pending) {
            try {
                deliverOutboxItem(item);
            } catch (Exception e) {
                log.warn("[WebhookOutbox] Error processing item {}: {}", item.getId(), e.getMessage());
            }
        }
    }

    static Duration calculateExponentialBackoff(int attempt) {
        // Attempt 1 -> 5s, Attempt 2 -> 20s, Attempt 3 -> 80s, Attempt 4 -> 320s
        long seconds = (long) Math.pow(4, Math.max(0, attempt - 1)) * 5L;
        return Duration.ofSeconds(seconds);
    }
}
