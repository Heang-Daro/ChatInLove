package org.dr.dto.integration;

import jakarta.validation.constraints.NotBlank;

public record GitHubCreatePrRequest(
        @NotBlank(message = "owner is required") String owner,
        @NotBlank(message = "repo is required") String repo,
        @NotBlank(message = "title is required") String title,
        @NotBlank(message = "head is required") String head,
        @NotBlank(message = "base is required") String base,
        String body
) {}
