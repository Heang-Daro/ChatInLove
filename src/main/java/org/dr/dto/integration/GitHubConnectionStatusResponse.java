package org.dr.dto.integration;

import lombok.Builder;

import java.time.Instant;

@Builder
public record GitHubConnectionStatusResponse(
        boolean connected,
        String githubUsername,
        String avatarUrl,
        String scopes,
        Instant connectedAt
) {}
