package org.dr.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "e2ee_one_time_pre_keys",
        indexes = @Index(name = "idx_e2ee_otpk_user_created", columnList = "user_id, created_at"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class E2eeOneTimePreKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "key_id", nullable = false)
    private Integer keyId;

    @Column(name = "public_key", nullable = false, columnDefinition = "TEXT")
    private String publicKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
