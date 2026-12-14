package org.dr.dto.billing;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCheckoutRequest(
        @NotBlank(message = "planCode is required")
        @Size(max = 32, message = "planCode must be at most 32 characters")
        String planCode
) {}
