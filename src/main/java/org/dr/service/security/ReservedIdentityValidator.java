package org.dr.service.security;

import java.util.Locale;
import java.util.Set;

/**
 * Prevents users and third-party bots from registering or renaming themselves
 * to impersonate official system accounts (e.g. {@code In Love}, {@code ChatInLove}, {@code system_bot}).
 */
public final class ReservedIdentityValidator {

    private static final Set<String> RESERVED_CANONICAL_NAMES = Set.of(
            "inlove",
            "inloveofficial",
            "inloveadmin",
            "inlovebot",
            "inloveteam",
            "inlovecare",
            "inlovecustomerservice",
            "chatinlove",
            "chatinloveofficial",
            "systembot"
    );

    private ReservedIdentityValidator() {}

    public static void assertNotReserved(String value, String fieldLabel) {
        if (value == null || value.isBlank()) {
            return;
        }
        String canonical = canonicalize(value);
        if (RESERVED_CANONICAL_NAMES.contains(canonical)) {
            throw new IllegalArgumentException(
                    "The " + fieldLabel + " '" + value.trim() + "' is reserved for official system accounts");
        }
    }

    static String canonicalize(String raw) {
        return raw.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s_\\-.]+", "");
    }
}
