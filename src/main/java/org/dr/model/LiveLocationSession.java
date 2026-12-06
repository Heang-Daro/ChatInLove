package org.dr.model;

import jakarta.persistence.*;
import lombok.*;
import org.dr.model.enums.LiveLocationStatus;

import java.time.Instant;

@Entity
@Table(name = "live_location_sessions",
        indexes = {
                @Index(name = "idx_live_loc_conv_status", columnList = "conversation_id, status"),
                @Index(name = "idx_live_loc_status_expires", columnList = "status, expires_at")
        })
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LiveLocationSession {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "conversation_id", nullable = false)
    private String conversationId;

    @Column(name = "message_id")
    private String messageId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false)
    private Double latitude;

    @Column(nullable = false)
    private Double longitude;

    @Column
    private Double heading;

    @Column
    private Double speed;

    @Column(length = 500)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LiveLocationStatus status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "last_updated_at", nullable = false)
    private Instant lastUpdatedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (startedAt == null) startedAt = now;
        if (lastUpdatedAt == null) lastUpdatedAt = now;
        if (status == null) status = LiveLocationStatus.ACTIVE;
    }
}
