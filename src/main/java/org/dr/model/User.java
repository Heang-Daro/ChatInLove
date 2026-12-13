package org.dr.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.enums.PlanTier;
import org.dr.model.enums.UserRole;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

@Entity
@Table(name = "users", uniqueConstraints = @UniqueConstraint(columnNames = "email"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User implements UserDetails {
    private static final long serialVersionUID = 1L;
    private static final SecureRandom SHARE_TOKEN_RANDOM = new SecureRandom();

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String username;

    /** Optional; users may add a profile image after registering. */
    @Column(nullable = true, length = 2048)
    private String profileImageUrl;

    /** Optional profile/banner foreground image; users may add it later. */
    @Column(nullable = true, length = 2048)
    private String foregroundImageUrl;

    /** Firebase Cloud Messaging registration token for push notifications. */
    @Column(nullable = true, length = 1024)
    private String fcmToken;

    /** Optional iOS PushKit VoIP token for CallKit wake-up. */
    @Column(nullable = true, length = 1024)
    private String voipToken;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserRole role;

    @Builder.Default
    @Column(name = "auth_provider", nullable = false, length = 32)
    private String authProvider = "LOCAL";

    @Column(name = "provider_id", length = 255)
    private String providerId;

    @Builder.Default
    @Column(name = "is_bot", nullable = false)
    private boolean isBot = false;

    @Builder.Default
    @Column(name = "is_verified", nullable = false)
    private boolean isVerified = false;

    @Column(name = "owner_id", length = 255)
    private String ownerId;

    /** Unique URL-safe token used for public profile deep-linking (/u/{shareToken}). */
    @Column(name = "share_token", unique = true, length = 128)
    private String shareToken;

    @Column(name = "display_name", length = 120)
    private String displayName;

    @Column(name = "bio", length = 500)
    private String bio;

    @Column(name = "preferred_language", length = 16)
    private String preferredLanguage;

    @Enumerated(EnumType.STRING)
    @Builder.Default
    @Column(name = "plan_tier", nullable = false, length = 16)
    private PlanTier planTier = PlanTier.FREE;

    @Column(name = "plan_expires_at")
    private Instant planExpiresAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<DeviceSession> deviceSessions;

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
        updatedAt = Instant.now();
        if (role == null) role = UserRole.USER;
        if (shareToken == null || shareToken.isBlank()) {
            shareToken = generateShareToken();
        }
    }

    public static String generateShareToken() {
        byte[] bytes = new byte[12];
        SHARE_TOKEN_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() { return passwordHash; }

    @Override
    public String getUsername() { return username; }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return true; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() { return true; }
}
