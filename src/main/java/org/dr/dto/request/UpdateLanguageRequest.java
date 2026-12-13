package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for updating the authenticated user's preferred app language.
 * Accepts ISO language codes supported by the frontend (en, km, zh, vi, ja, ko, fr, es).
 */
public record UpdateLanguageRequest(
        @NotBlank(message = "Language code is required")
        @Size(max = 16, message = "Language code must be at most 16 characters")
        String language
) {
}
