package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Persisted metadata for stored media objects (encrypted ciphertext blobs and legacy uploads).
 *
 * <p>Security invariant: never persists decryption keys ({@code aesKey}), {@code iv},
 * plaintext hashes, encrypted original filenames, or media dimensions/EXIF.
 */
@Entity
@Table(name = "media_objects")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MediaObject {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "uploader_id", nullable = false, length = 64)
    private String uploaderId;

    @Column(name = "conversation_id", length = 255)
    private String conversationId;

    @Column(name = "upload_session_id", length = 64)
    private String uploadSessionId;

    @Column(name = "storage_backend", nullable = false, length = 24)
    @Builder.Default
    private String storageBackend = "LOCAL";

    @Column(name = "storage_key", nullable = false, columnDefinition = "TEXT")
    private String storageKey;

    @Column(name = "is_encrypted", nullable = false)
    @Builder.Default
    private boolean isEncrypted = false;

    @Column(name = "encrypted_size_bytes")
    private Long encryptedSizeBytes;

    @Column(name = "encrypted_sha256", length = 64)
    private String encryptedSha256;

    @Column(name = "content_type", nullable = false, length = 128)
    @Builder.Default
    private String contentType = "application/octet-stream";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (contentType == null || contentType.isBlank()) {
            contentType = "application/octet-stream";
        }
        if (storageBackend == null || storageBackend.isBlank()) {
            storageBackend = "LOCAL";
        }
    }
}
