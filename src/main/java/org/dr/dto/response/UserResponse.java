package org.dr.dto.response;

import lombok.Builder;

import java.time.Instant;

@Builder
public record UserResponse(
        String id,
        String email,
        String username,
        String profileImageUrl,
        String foregroundImageUrl,
        boolean isBot,
        String shareToken,
        String displayName,
        String bio,
        String preferredLanguage,
        String planTier,
        Instant planExpiresAt,
        boolean isVerified
) {
    public UserResponse(String id, String email, String username) {
        this(id, email, username, null, null, false, null, null, null, null, "FREE", null, false);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, false, null, null, null, null, "FREE", null, false);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, null, null, null, null, "FREE", null, false);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot,
                        String shareToken, String displayName, String bio) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, shareToken, displayName, bio, null, "FREE", null, false);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot,
                        String shareToken, String displayName, String bio, String preferredLanguage) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, shareToken, displayName, bio, preferredLanguage, "FREE", null, false);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot,
                        String shareToken, String displayName, String bio, String preferredLanguage,
                        String planTier, Instant planExpiresAt) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, shareToken, displayName, bio, preferredLanguage, planTier, planExpiresAt, false);
    }
}
