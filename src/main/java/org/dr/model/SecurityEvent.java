package org.dr.model;

import jakarta.persistence.*;
import lombok.*;
import org.dr.model.enums.SecuritySeverity;

import java.time.Instant;

@Entity
@Table(name = "security_events",
        indexes = {
                @Index(name = "idx_sec_events_created_at", columnList = "created_at"),
                @Index(name = "idx_sec_events_ip_created", columnList = "ip_address, created_at"),
                @Index(name = "idx_sec_events_severity_created", columnList = "severity, created_at")
        })
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SecurityEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SecuritySeverity severity;

    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    @Column(name = "user_id")
    private String userId;

    @Column(length = 255)
    private String email;

    @Column(length = 255)
    private String path;

    @Column(name = "user_agent", length = 512)
    private String userAgent;

    @Column(columnDefinition = "TEXT")
    private String details;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
