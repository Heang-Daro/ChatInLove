package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Tracks monthly usage count per (bot, user, YYYY-MM period) for enforcing
 * free-tier bot quotas (e.g., Resume Builder PDF generations).
 */
@Entity
@Table(name = "bot_usage_quotas",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_bot_usage_quotas_bot_user_period",
                columnNames = {"bot_id", "user_id", "period_key"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BotUsageQuota {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "bot_id", nullable = false, length = 36)
    private String botId;

    @Column(name = "user_id", nullable = false, length = 36)
    private String userId;

    @Column(name = "period_key", nullable = false, length = 16)
    private String periodKey;

    @Builder.Default
    @Column(name = "used_count", nullable = false)
    private int usedCount = 0;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = Instant.now();
    }
}
