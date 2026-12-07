package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateBotRequest(
        @NotBlank(message = "Bot name is required")
        @Size(min = 2, max = 120, message = "Bot name must be between 2 and 120 characters")
        String name,

        @NotBlank(message = "Bot username is required")
        @Size(min = 5, max = 50, message = "Bot username must be between 5 and 50 characters")
        String username,

        @Size(max = 1000, message = "Description must be at most 1000 characters")
        String description
) {}
