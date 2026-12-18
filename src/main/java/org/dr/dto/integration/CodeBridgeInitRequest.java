package org.dr.dto.integration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CodeBridgeInitRequest(
        @NotBlank(message = "deviceName is required")
        @Size(max = 120)
        String deviceName,

        @NotBlank(message = "workspaceName is required")
        @Size(max = 255)
        String workspaceName
) {}
