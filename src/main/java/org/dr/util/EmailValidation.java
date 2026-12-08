package org.dr.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Strict email syntax validator requiring a valid local-part, domain labels, and at least a 2-letter TLD
 * (e.g. {@code user@gmail.com}). Rejects malformed addresses such as {@code 00000000@g} or {@code user@gmail}
 * before any database lookup or failed-login logging occurs.
 */
public final class EmailValidation {

    /**
     * Regex requiring {@code local@domain.tld} (no consecutive dots, TLD >= 2 letters).
     */
    public static final String STRICT_EMAIL_REGEX =
            "^(?!.*\\.\\.)(?=.{3,254}$)[A-Za-z0-9](?:[A-Za-z0-9._%+-]{0,62}[A-Za-z0-9])?@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}$";

    /**
     * Allows empty string at Bean Validation level so OAuth requests with {@code email: ""} are not rejected;
     * local auth flows still reject blank emails before any DB query.
     */
    public static final String OPTIONAL_STRICT_EMAIL_REGEX = "^$|" + STRICT_EMAIL_REGEX;

    private static final Pattern STRICT_PATTERN = Pattern.compile(STRICT_EMAIL_REGEX);

    private EmailValidation() {}

    public static boolean isValid(String rawEmail) {
        if (rawEmail == null) return false;
        String trimmed = rawEmail.trim();
        if (trimmed.isEmpty() || trimmed.length() > 254 || trimmed.contains("..")) {
            return false;
        }
        return STRICT_PATTERN.matcher(trimmed).matches();
    }

    /**
     * Normalizes (trim + lowercase) and validates strict email syntax, throwing
     * {@link IllegalArgumentException} (HTTP 400) before any DB call if invalid.
     */
    public static String normalizeAndRequireValid(String rawEmail) {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw new IllegalArgumentException("Email is required");
        }
        String normalized = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (!isValid(normalized)) {
            throw new IllegalArgumentException("Invalid email format (expected e.g. user@gmail.com)");
        }
        return normalized;
    }
}
