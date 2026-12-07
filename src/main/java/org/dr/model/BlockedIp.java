package org.dr.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "blocked_ips",
        indexes = @Index(name = "idx_blocked_ips_active", columnList = "active, expires_at"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BlockedIp {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "ip_address", nullable = false, unique = true, length = 64)
    private String ipAddress;

    @Column(nullable = false, length = 512)
    private String reason;

    @Column(name = "blocked_by", nullable = false, length = 128)
    private String blockedBy;

    @Column(name = "blocked_at", nullable = false)
    private Instant blockedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Builder.Default
    @Column(nullable = false)
    private boolean active = true;

    @PrePersist
    protected void onCreate() {
        if (blockedAt == null) blockedAt = Instant.now();
    }

    public boolean isCurrentlyBlocked(Instant now) {
        return active && (expiresAt == null || expiresAt.isAfter(now));
    }
}
