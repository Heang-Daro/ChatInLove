package org.dr.dto.response;

import lombok.Builder;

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
        String preferredLanguage
) {
    public UserResponse(String id, String email, String username) {
        this(id, email, username, null, null, false, null, null, null, null);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, false, null, null, null, null);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, null, null, null, null);
    }

    public UserResponse(String id, String email, String username,
                        String profileImageUrl, String foregroundImageUrl, boolean isBot,
                        String shareToken, String displayName, String bio) {
        this(id, email, username, profileImageUrl, foregroundImageUrl, isBot, shareToken, displayName, bio, null);
    }
}
