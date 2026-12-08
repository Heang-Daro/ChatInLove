package org.dr.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Validated request body for bulk-purging spam accounts on a disposable/reserved domain.
 */
public record PurgeSpamUsersRequest(
        @Size(max = 120, message = "domain must be at most 120 characters")
        @Pattern(regexp = "^@?[a-zA-Z0-9.-]+$", message = "Invalid domain format")
        String domain
) {
}
