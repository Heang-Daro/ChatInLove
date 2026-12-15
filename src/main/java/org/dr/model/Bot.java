package org.dr.model;

import jakarta.persistence.*;
import lombok.*;
import org.dr.dto.bot.BotAutoReplyRuleDto;
import org.dr.dto.bot.BotCommandDto;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import org.dr.util.WebhookSecretConverter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "bots")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Bot {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "bot_user_id", nullable = false, unique = true)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private User botUser;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "bot_token_hash", nullable = false, unique = true, length = 64)
    private String botTokenHash;

    @Column(name = "webhook_url", columnDefinition = "TEXT")
    private String webhookUrl;

    @Convert(converter = WebhookSecretConverter.class)
    @Column(name = "webhook_secret", length = 512)
    private String webhookSecret;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "commands", nullable = false)
    @Builder.Default
    private List<BotCommandDto> commands = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "auto_reply_rules", nullable = false)
    @Builder.Default
    private List<BotAutoReplyRuleDto> autoReplyRules = new ArrayList<>();

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(name = "is_system", nullable = false)
    @Builder.Default
    private boolean isSystem = false;

    @Column(name = "is_official", nullable = false)
    @Builder.Default
    private boolean isOfficial = false;

    @Column(name = "is_verified", nullable = false)
    @Builder.Default
    private boolean isVerified = false;

    @Column(name = "is_featured", nullable = false)
    @Builder.Default
    private boolean isFeatured = false;

    @Column(name = "allow_user_messages", nullable = false)
    @Builder.Default
    private boolean allowUserMessages = true;

    @Column(name = "allow_calls", nullable = false)
    @Builder.Default
    private boolean allowCalls = false;

    @Column(name = "allow_voice", nullable = false)
    @Builder.Default
    private boolean allowVoice = false;

    @Column(name = "allow_files", nullable = false)
    @Builder.Default
    private boolean allowFiles = true;

    @Column(name = "allow_group_invite", nullable = false)
    @Builder.Default
    private boolean allowGroupInvite = true;

    @Column(name = "receive_all_group_messages", nullable = false)
    @Builder.Default
    private boolean receiveAllGroupMessages = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (commands == null) commands = new ArrayList<>();
        if (autoReplyRules == null) autoReplyRules = new ArrayList<>();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
        if (commands == null) commands = new ArrayList<>();
        if (autoReplyRules == null) autoReplyRules = new ArrayList<>();
    }
}
