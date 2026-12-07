package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.dr.model.enums.MessageType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

@Entity
@Table(name = "messages")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Message {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Conversation conversation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sender_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private User sender;

    @Column(nullable = false)
    @Builder.Default
    private boolean isRead = false;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private MessageType type;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "is_encrypted", nullable = false)
    @Builder.Default
    private boolean isEncrypted = false;

    @Column(name = "encryption_algorithm", length = 64)
    private String encryptionAlgorithm;

    @Column(name = "sender_key_version")
    private Integer senderKeyVersion;

    @Column(name = "encryption_iv", length = 255)
    private String encryptionIv;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata")
    private Map<String, Object> metadata;
    

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = true)
    private Instant editedAt;

    @Column(nullable = true)
    private Instant deletedAt;  // Soft delete

    @Column(nullable = true)
    private String relatedCallId;  // For CALL type messages

    /**
     * Monotonic server-side cursor used for delta sync.
     *
     * <p>The value is assigned by the database (see migration
     * {@code V2__performance_indexes_and_delta_sync.sql}), therefore the column
     * is not insertable/updatable by Hibernate — otherwise the column would be
     * written as NULL and the default would never fire.
     */
    @Column(name = "sequence_id", insertable = false, updatable = false)
    private Long sequenceId;

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
    }
}