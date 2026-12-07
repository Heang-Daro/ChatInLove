package org.dr.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;

public record LoginRequest(
        String provider,

        @Email(message = "Email should be valid")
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
