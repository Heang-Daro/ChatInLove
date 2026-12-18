package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.util.WebhookSecretConverter;

import java.time.Instant;

@Entity
@Table(name = "user_github_connections")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserGitHubConnection {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", nullable = false, unique = true, length = 36)
    private String userId;

    @Column(name = "github_user_id")
    private Long githubUserId;

    @Column(name = "github_username", nullable = false, length = 120)
    private String githubUsername;

    @Column(name = "avatar_url", columnDefinition = "TEXT")
    private String avatarUrl;

    @Convert(converter = WebhookSecretConverter.class)
    @Column(name = "access_token_encrypted", nullable = false, columnDefinition = "TEXT")
    private String accessToken;

    @Column(name = "scopes", length = 255)
    private String scopes;

    @Column(name = "connected_at", nullable = false, updatable = false)
    private Instant connectedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (connectedAt == null) connectedAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
