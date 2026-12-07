package org.dr.dto.response;

import lombok.Builder;

/**
 * Public-safe user profile preview returned by {@code GET /api/public/profiles/shared/{shareToken}}.
 * Intentionally excludes all sensitive fields (email, passwordHash, deviceSessions, tokens, role, etc.).
 */
@Builder
public record SharedProfileResponse(
        String userId,
        String username,
        String displayName,
        String avatarUrl,
        String foregroundUrl,
        String bio,
        String shareToken
) {}
