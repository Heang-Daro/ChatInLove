package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateUsernameRequest(
        @NotBlank(message = "username is required")
        @Size(min = 2, max = 50, message = "username must be between 2 and 50 characters")
        String username
) {
}
