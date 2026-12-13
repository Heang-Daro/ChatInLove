package org.dr.service.socbot;

import java.util.Locale;

/**
 * Immutable execution context passed to a {@link SocBotCommand}.
 */
public record SocBotCommandContext(
        String botUserId,
        String chatId,
        String adminEmail,
        String rawInput
) {
    public String normalizedInput() {
        return rawInput == null ? "" : rawInput.trim();
    }

    public String commandToken() {
        String trimmed = normalizedInput();
        if (trimmed.isEmpty()) return "";
        int spaceIdx = trimmed.indexOf(' ');
        String first = spaceIdx >= 0 ? trimmed.substring(0, spaceIdx) : trimmed;
        return first.toLowerCase(Locale.ROOT);
    }

    public String[] parts() {
        String trimmed = normalizedInput();
        return trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
    }
}
