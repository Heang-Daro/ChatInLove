package org.dr.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateProfileRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Email should be valid")
        String email,

        @NotBlank(message = "Username is required")
        @Size(min = 2, max = 50, message = "Username must be between 2 and 50 characters")
        String username,

        @Size(max = 120, message = "Display name must be at most 120 characters")
        String displayName,

        @Size(max = 500, message = "Bio must be at most 500 characters")
        String bio
) {
    /** Backwards-compatible constructor for clients sending only email and username. */
    public UpdateProfileRequest(String email, String username) {
        this(email, username, null, null);
    }
}
