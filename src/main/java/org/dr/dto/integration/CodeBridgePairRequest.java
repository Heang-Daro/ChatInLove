package org.dr.dto.integration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CodeBridgePairRequest(
        @NotBlank(message = "pairingCode is required")
        @Size(min = 4, max = 16)
        String pairingCode
) {}
