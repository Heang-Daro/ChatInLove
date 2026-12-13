package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.dr.model.enums.ConversationMemberRole;

import java.time.Instant;

@Entity
@Table(name = "conversation_members", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"conversation_id", "user_id"})
})
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ConversationMember {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Conversation conversation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ConversationMemberRole role;

    @Column(nullable = false)
    private Instant joinedAt;

    @Column(nullable = true)
    private Instant leftAt;

    @Column(nullable = true)
    private String lastReadMessageId;

    @Builder.Default
    @Column(nullable = false)
    private boolean canSendMessages = true;

    @Builder.Default
    @Column(nullable = false)
    private boolean canSendMedia = true;

    @Builder.Default
    @Column(nullable = false)
    private boolean canSendVoice = true;

    @Builder.Default
    @Column(nullable = false)
    private boolean canAddMembers = false;

    @Builder.Default
    @Column(nullable = false)
    private boolean canRemoveMembers = false;

    @Builder.Default
    @Column(nullable = false)
    private boolean canEditGroupInfo = false;

    @Builder.Default
    @Column(nullable = false)
    private boolean canStartCalls = true;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public void applyDefaultPermissionsForRole(ConversationMemberRole targetRole) {
        boolean isPrivileged = targetRole == ConversationMemberRole.OWNER
                || targetRole == ConversationMemberRole.ADMIN;
        this.canSendMessages = true;
        this.canSendMedia = true;
        this.canSendVoice = true;
        this.canStartCalls = true;
        this.canAddMembers = isPrivileged;
        this.canRemoveMembers = isPrivileged;
        this.canEditGroupInfo = isPrivileged;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
        joinedAt = Instant.now();
    }
}
