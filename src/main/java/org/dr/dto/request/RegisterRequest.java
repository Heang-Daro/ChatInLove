package org.dr.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.dr.util.EmailValidation;

public record RegisterRequest(
        String provider,

        @Pattern(regexp = EmailValidation.OPTIONAL_STRICT_EMAIL_REGEX, message = "Invalid email format (expected e.g. user@gmail.com)")
        String email,

        @Size(min = 2, max = 50, message = "Username must be between 2 and 50 characters")
        String username,

        String password,

        String idToken,

        /** Optional location of the device, captured on registration. */
        @Valid
        DeviceLocationRequest location
) {
    /** Backwards-compatible constructor for local email/username/password registration. */
    public RegisterRequest(String email, String username, String password, DeviceLocationRequest location) {
        this("LOCAL", email, username, password, null, location);
    }
}
