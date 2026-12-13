package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.dr.util.EmailValidation;

public record UpdateProfileRequest(
        @NotBlank(message = "Email is required")
        @Pattern(regexp = EmailValidation.STRICT_EMAIL_REGEX, message = "Invalid email format (expected e.g. user@gmail.com)")
        String email,

        @NotBlank(message = "Username is required")
        @Size(min = 2, max = 50, message = "Username must be between 2 and 50 characters")
        String username,

        @Size(max = 120, message = "Display name must be at most 120 characters")
        String displayName,

        @Size(max = 500, message = "Bio must be at most 500 characters")
        String bio,

        @Size(max = 16, message = "Preferred language must be at most 16 characters")
        String preferredLanguage
) {
    /** Backwards-compatible constructor for clients sending profile fields without language. */
    public UpdateProfileRequest(String email, String username, String displayName, String bio) {
        this(email, username, displayName, bio, null);
    }

    /** Backwards-compatible constructor for clients sending only email and username. */
    public UpdateProfileRequest(String email, String username) {
        this(email, username, null, null, null);
    }
}
