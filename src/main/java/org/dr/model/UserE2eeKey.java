package org.dr.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "user_e2ee_keys")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserE2eeKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", nullable = false, unique = true)
    private String userId;

    @Column(name = "identity_public_key", nullable = false, columnDefinition = "TEXT")
    private String identityPublicKey;

    @Column(name = "signed_pre_key", columnDefinition = "TEXT")
    private String signedPreKey;

    @Column(name = "signed_pre_key_signature", columnDefinition = "TEXT")
    private String signedPreKeySignature;

    @Builder.Default
    @Column(nullable = false, length = 64)
    private String algorithm = "X25519-AES-GCM";

    @Builder.Default
    @Column(name = "key_version", nullable = false)
    private Integer keyVersion = 1;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (algorithm == null || algorithm.isBlank()) algorithm = "X25519-AES-GCM";
        if (keyVersion == null) keyVersion = 1;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
