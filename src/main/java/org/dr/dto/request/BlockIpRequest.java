package org.dr.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Validated request body for manually banning an IP address via the SOC admin endpoint.
 */
public record BlockIpRequest(
        @NotBlank(message = "ipAddress is required")
        @Size(max = 64, message = "ipAddress must be at most 64 characters")
        @Pattern(regexp = "^[0-9a-fA-F:.]+$", message = "Invalid IP address format")
        String ipAddress,

        @Size(max = 255, message = "reason must be at most 255 characters")
        String reason,

        @Min(value = 1, message = "durationHours must be at least 1")
        @Max(value = 8760, message = "durationHours must be at most 8760 (1 year)")
        Integer durationHours
) {
}
