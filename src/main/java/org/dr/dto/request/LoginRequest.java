package org.dr.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.dr.util.EmailValidation;

public record LoginRequest(
        String provider,

        @Pattern(regexp = EmailValidation.OPTIONAL_STRICT_EMAIL_REGEX, message = "Invalid email format (expected e.g. user@gmail.com)")
        String email,

        String password,

        String idToken,

        String username,

        /** Optional location of the device, captured on login. */
        @Valid
        DeviceLocationRequest location
) {
    /** Backwards-compatible constructor for local email/password login. */
    public LoginRequest(String email, String password, DeviceLocationRequest location) {
        this("LOCAL", email, password, null, null, location);
    }
}
