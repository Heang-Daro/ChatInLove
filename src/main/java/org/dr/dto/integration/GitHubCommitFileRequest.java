package org.dr.dto.integration;

import jakarta.validation.constraints.NotBlank;

public record GitHubCommitFileRequest(
        @NotBlank(message = "owner is required") String owner,
        @NotBlank(message = "repo is required") String repo,
        @NotBlank(message = "path is required") String path,
        @NotBlank(message = "content is required") String content,
        @NotBlank(message = "message is required") String message,
        String branch,
        String baseBranch
) {}
