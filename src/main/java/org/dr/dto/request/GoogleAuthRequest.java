package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;

public record GoogleAuthRequest(
        @NotBlank(message = "idToken is required")
        String idToken,
        String username,
        DeviceLocationRequest location
) {
}
