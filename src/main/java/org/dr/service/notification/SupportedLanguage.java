package org.dr.service.notification;

import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Languages supported by the ChatInLove client and system notifications.
 * Matches the frontend {@code kSupportedAppLanguages} list.
 */
public enum SupportedLanguage {
    EN("en", Locale.ENGLISH, ZoneId.of("UTC"), "UTC"),
    KM("km", Locale.forLanguageTag("km-KH"), ZoneId.of("Asia/Phnom_Penh"), "UTC+7"),
    ZH("zh", Locale.SIMPLIFIED_CHINESE, ZoneId.of("Asia/Shanghai"), "UTC+8"),
    VI("vi", Locale.forLanguageTag("vi-VN"), ZoneId.of("Asia/Ho_Chi_Minh"), "UTC+7"),
    JA("ja", Locale.JAPANESE, ZoneId.of("Asia/Tokyo"), "UTC+9"),
    KO("ko", Locale.KOREAN, ZoneId.of("Asia/Seoul"), "UTC+9"),
    FR("fr", Locale.FRENCH, ZoneId.of("Europe/Paris"), "Paris"),
    ES("es", Locale.forLanguageTag("es-ES"), ZoneId.of("Europe/Madrid"), "Madrid");

    private static final Map<String, SupportedLanguage> BY_CODE = Map.of(
            "en", EN,
            "km", KM,
            "zh", ZH,
            "vi", VI,
            "ja", JA,
            "ko", KO,
            "fr", FR,
            "es", ES
    );

    private static final Map<String, SupportedLanguage> BY_COUNTRY = Map.ofEntries(
            Map.entry("cambodia", KM),
            Map.entry("kh", KM),
            Map.entry("china", ZH),
            Map.entry("cn", ZH),
            Map.entry("taiwan", ZH),
            Map.entry("tw", ZH),
            Map.entry("hong kong", ZH),
            Map.entry("hk", ZH),
            Map.entry("vietnam", VI),
            Map.entry("vn", VI),
            Map.entry("japan", JA),
            Map.entry("jp", JA),
            Map.entry("south korea", KO),
            Map.entry("korea", KO),
            Map.entry("kr", KO),
            Map.entry("france", FR),
            Map.entry("fr", FR),
            Map.entry("spain", ES),
            Map.entry("es", ES),
            Map.entry("mexico", ES),
            Map.entry("mx", ES)
    );

    private final String code;
    private final Locale locale;
    private final ZoneId defaultZone;
    private final String zoneLabel;

    SupportedLanguage(String code, Locale locale, ZoneId defaultZone, String zoneLabel) {
        this.code = code;
        this.locale = locale;
        this.defaultZone = defaultZone;
        this.zoneLabel = zoneLabel;
    }

    public String code() {
        return code;
    }

    public Locale locale() {
        return locale;
    }

    public ZoneId defaultZone() {
        return defaultZone;
    }

    public String zoneLabel() {
        return zoneLabel;
    }

    /**
     * Parses a single language tag (e.g. {@code "km"}, {@code "km-KH"}, {@code "zh_Hans"})
     * or an {@code Accept-Language} header (e.g. {@code "km-KH,km;q=0.9,en;q=0.8"}).
     */
    public static Optional<SupportedLanguage> parseTag(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String[] candidates = raw.split(",");
        for (String candidate : candidates) {
            String tag = candidate.split(";")[0].trim().toLowerCase(Locale.ROOT);
            if (tag.isEmpty()) {
                continue;
            }
            int sep = Math.min(
                    tag.indexOf('-') >= 0 ? tag.indexOf('-') : Integer.MAX_VALUE,
                    tag.indexOf('_') >= 0 ? tag.indexOf('_') : Integer.MAX_VALUE
            );
            String primary = sep < Integer.MAX_VALUE ? tag.substring(0, sep) : tag;
            SupportedLanguage match = BY_CODE.get(primary);
            if (match != null) {
                return Optional.of(match);
            }
        }
        return Optional.empty();
    }

    /**
     * Validates and normalizes a user-supplied language code to one of the 8 supported codes.
     */
    public static String requireSupportedCode(String raw) {
        return parseTag(raw)
                .map(SupportedLanguage::code)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported language '" + raw + "'. Supported languages: en, km, zh, vi, ja, ko, fr, es"));
    }

    public static SupportedLanguage resolve(String preferredLanguage, String country) {
        Optional<SupportedLanguage> explicit = parseTag(preferredLanguage);
        if (explicit.isPresent()) {
            return explicit.get();
        }
        if (country != null && !country.isBlank()) {
            SupportedLanguage byCountry = BY_COUNTRY.get(country.trim().toLowerCase(Locale.ROOT));
            if (byCountry != null) {
                return byCountry;
            }
        }
        return EN;
    }
}
