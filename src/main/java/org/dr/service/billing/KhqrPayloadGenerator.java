package org.dr.service.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Locale;

/**
 * Pure EMVCo / NBC Bakong KHQR payload builder with CRC-16/CCITT-FALSE and MD5 digest.
 */
public final class KhqrPayloadGenerator {

    private KhqrPayloadGenerator() {}

    public record GeneratedKhqr(String payload, String md5) {}

    public static GeneratedKhqr generateDynamicKhqr(
            String bakongAccountId,
            String merchantName,
            String merchantCity,
            BigDecimal amount,
            String currency,
            String billNumber,
            Instant createdAt,
            Instant expiresAt
    ) {
        String cleanAccount = sanitize(bakongAccountId, "chatinlove@bkrt", 32);
        String cleanName = sanitize(merchantName, "ChatInLove", 25);
        String cleanCity = sanitize(merchantCity, "Phnom Penh", 15);
        String currUpper = currency == null ? "USD" : currency.trim().toUpperCase(Locale.ROOT);
        String currencyCode = "KHR".equals(currUpper) ? "116" : "840";
        String formattedAmount = "KHR".equals(currUpper)
                ? amount.setScale(0, RoundingMode.HALF_UP).toPlainString()
                : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String cleanBill = sanitize(billNumber, "INV", 25);

        long createdMs = (createdAt != null ? createdAt : Instant.now()).toEpochMilli();
        long expiresMs = (expiresAt != null ? expiresAt : Instant.now().plusSeconds(900)).toEpochMilli();

        StringBuilder body = new StringBuilder();
        body.append(tlv("00", "01"));
        body.append(tlv("01", "12"));
        body.append(tlv("29", tlv("00", cleanAccount)));
        body.append(tlv("52", "5999"));
        body.append(tlv("53", currencyCode));
        body.append(tlv("54", formattedAmount));
        body.append(tlv("58", "KH"));
        body.append(tlv("59", cleanName));
        body.append(tlv("60", cleanCity));
        body.append(tlv("62", tlv("01", cleanBill)));
        body.append(tlv("99", tlv("00", String.valueOf(createdMs)) + tlv("01", String.valueOf(expiresMs))));

        String withoutCrc = body + "6304";
        String crc = crc16CcittFalse(withoutCrc);
        String fullPayload = withoutCrc + crc;
        return new GeneratedKhqr(fullPayload, md5Hex(fullPayload));
    }

    private static String tlv(String tag, String value) {
        String len = String.format(Locale.ROOT, "%02d", value.length());
        return tag + len + value;
    }

    private static String sanitize(String raw, String fallback, int maxLen) {
        String val = (raw == null || raw.isBlank()) ? fallback : raw.trim();
        return val.length() > maxLen ? val.substring(0, maxLen) : val;
    }

    static String crc16CcittFalse(String input) {
        int crc = 0xFFFF;
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x8000) != 0) {
                    crc = (crc << 1) ^ 0x1021;
                } else {
                    crc <<= 1;
                }
                crc &= 0xFFFF;
            }
        }
        return String.format(Locale.ROOT, "%04X", crc);
    }

    static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (byte b : digest) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 algorithm not available", e);
        }
    }
}
