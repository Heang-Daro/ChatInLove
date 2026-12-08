package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Validated batch lookup request for user E2EE public key bundles.
 */
public record BatchKeyBundleRequest(
        @NotNull(message = "userIds is required")
        @Size(max = 100, message = "At most 100 userIds may be requested per batch")
        List<@NotBlank(message = "userId must not be blank") @Size(max = 64) String> userIds
) {
}
