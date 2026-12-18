package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "user_code_bridges")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserCodeBridge {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", length = 36)
    private String userId;

    @Column(name = "device_name", nullable = false, length = 120)
    private String deviceName;

    @Column(name = "workspace_name", nullable = false, length = 255)
    private String workspaceName;

    @Column(name = "pairing_code", nullable = false, length = 16)
    private String pairingCode;

    @Column(name = "bridge_token_hash", nullable = false, unique = true, length = 64)
    private String bridgeTokenHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    @Builder.Default
    private BridgeStatus status = BridgeStatus.PENDING_PAIR;

    @Column(name = "pairing_expires_at", nullable = false)
    private Instant pairingExpiresAt;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (status == null) status = BridgeStatus.PENDING_PAIR;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public enum BridgeStatus {
        PENDING_PAIR,
        ACTIVE,
        REVOKED
    }
}
