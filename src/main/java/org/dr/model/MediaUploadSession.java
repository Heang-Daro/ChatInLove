package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "media_upload_sessions")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MediaUploadSession {

    @Id
    @Column(length = 64)
    private String uploadId;

    @Column(nullable = false, length = 64)
    private String uploaderId;

    @Column(nullable = false)
    private String fileName;

    @Column(nullable = false, length = 100)
    private String mimeType;

    @Column(nullable = false)
    private Long totalSize;

    @Column(nullable = false)
    @Builder.Default
    private Long uploadedBytes = 0L;

    @Column(length = 64)
    private String expectedSha256;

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

    @Column(name = "media_object_id", length = 64)
    private String mediaObjectId;

    @Column(name = "conversation_id", length = 255)
    private String conversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private UploadStatus status = UploadStatus.UPLOADING;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String tempFilePath;

    @Column(columnDefinition = "TEXT")
    private String finalFilePath;

    @Column(columnDefinition = "TEXT")
    private String hlsMasterPlaylistPath;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (uploadedBytes == null) uploadedBytes = 0L;
        if (status == null) status = UploadStatus.UPLOADING;
        if (contentType == null || contentType.isBlank()) contentType = "application/octet-stream";
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public enum UploadStatus {
        UPLOADING,
        COMPLETED,
        PROCESSING,
        FAILED,
        EXPIRED
    }
}
