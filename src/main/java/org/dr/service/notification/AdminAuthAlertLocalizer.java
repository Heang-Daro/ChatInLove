package org.dr.service.notification;

import org.dr.dto.bot.AuthActivityAlertEvent;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Map;

/**
 * Formats localized, human-readable admin logger bot alerts (keeping audit fields
 * such as username, email, provider, IP, device, location, and readable timestamp)
 * for all 8 supported languages ({@link SupportedLanguage}).
 */
public final class AdminAuthAlertLocalizer {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm");

    private record Template(
            String registerHeader,
            String loginHeader,
            String userLabel,
            String providerLabel,
            String ipLabel,
            String deviceLabel,
            String locationLabel,
            String timeLabel,
            String unknownUser
    ) {}

    private static final Map<SupportedLanguage, Template> TEMPLATES = buildTemplates();

    private AdminAuthAlertLocalizer() {}

    public static String format(AuthActivityAlertEvent event, SupportedLanguage language) {
        SupportedLanguage lang = language != null ? language : SupportedLanguage.EN;
        Template t = TEMPLATES.getOrDefault(lang, TEMPLATES.get(SupportedLanguage.EN));

        boolean isRegister = event.eventType() == AuthActivityAlertEvent.EventType.REGISTER;
        StringBuilder sb = new StringBuilder();
        sb.append(isRegister ? t.registerHeader() : t.loginHeader()).append("\n");

        String username = safeField(event.username(), t.unknownUser());
        String email = safeField(event.email(), "—");
        sb.append("• ").append(t.userLabel()).append(": ").append(username).append(" (").append(email).append(")\n");

        if (event.provider() != null && !event.provider().isBlank()) {
            sb.append("• ").append(t.providerLabel()).append(": ").append(event.provider().trim()).append("\n");
        }
        if (event.ipAddress() != null && !event.ipAddress().isBlank()) {
            sb.append("• ").append(t.ipLabel()).append(": ").append(event.ipAddress().trim()).append("\n");
        }

        String device = formatDevice(event.deviceType(), event.deviceName());
        if (device != null) {
            sb.append("• ").append(t.deviceLabel()).append(": ").append(device).append("\n");
        }

        String location = formatLocation(event.city(), event.country());
        if (location != null) {
            sb.append("• ").append(t.locationLabel()).append(": ").append(location).append("\n");
        }

        Instant ts = event.occurredAt() != null ? event.occurredAt() : Instant.now();
        String formattedTime = TIME_FORMATTER.withZone(lang.defaultZone()).format(ts)
                + " (" + lang.zoneLabel() + ")";
        sb.append("• ").append(t.timeLabel()).append(": ").append(formattedTime);
        return sb.toString();
    }

    private static String formatDevice(String deviceType, String deviceName) {
        boolean hasType = deviceType != null && !deviceType.isBlank();
        boolean hasName = deviceName != null && !deviceName.isBlank();
        if (hasType && hasName) {
            return deviceName.trim() + " (" + deviceType.trim() + ")";
        }
        if (hasName) return deviceName.trim();
        if (hasType) return deviceType.trim();
        return null;
    }

    private static String formatLocation(String city, String country) {
        boolean hasCity = city != null && !city.isBlank();
        boolean hasCountry = country != null && !country.isBlank();
        if (hasCity && hasCountry) return city.trim() + ", " + country.trim();
        if (hasCountry) return country.trim();
        if (hasCity) return city.trim();
        return null;
    }

    private static String safeField(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private static Map<SupportedLanguage, Template> buildTemplates() {
        EnumMap<SupportedLanguage, Template> map = new EnumMap<>(SupportedLanguage.class);

        map.put(SupportedLanguage.EN, new Template(
                "🆕 New Account Registered", "🔐 Account Login",
                "User", "Provider", "IP", "Device", "Location", "Time", "Unknown"));

        map.put(SupportedLanguage.KM, new Template(
                "🆕 មានគណនីថ្មីបានចុះឈ្មោះ", "🔐 មានការចូលប្រើគណនី",
                "អ្នកប្រើប្រាស់", "វិធីចូលប្រើ", "IP", "ឧបករណ៍", "ទីតាំង", "ម៉ោង", "មិនស្គាល់"));

        map.put(SupportedLanguage.ZH, new Template(
                "🆕 新账号注册", "🔐 账号登录",
                "用户", "方式", "IP", "设备", "地点", "时间", "未知"));

        map.put(SupportedLanguage.VI, new Template(
                "🆕 Tài khoản mới đã đăng ký", "🔐 Đăng nhập tài khoản",
                "Người dùng", "Phương thức", "IP", "Thiết bị", "Vị trí", "Thời gian", "Không rõ"));

        map.put(SupportedLanguage.JA, new Template(
                "🆕 新規アカウント登録", "🔐 アカウントログイン",
                "ユーザー", "認証方式", "IP", "端末", "場所", "日時", "不明"));

        map.put(SupportedLanguage.KO, new Template(
                "🆕 새 계정 등록", "🔐 계정 로그인",
                "사용자", "인증 방식", "IP", "기기", "위치", "시간", "알 수 없음"));

        map.put(SupportedLanguage.FR, new Template(
                "🆕 Nouveau compte enregistré", "🔐 Connexion au compte",
                "Utilisateur", "Méthode", "IP", "Appareil", "Lieu", "Heure", "Inconnu"));

        map.put(SupportedLanguage.ES, new Template(
                "🆕 Nueva cuenta registrada", "🔐 Inicio de sesión",
                "Usuario", "Método", "IP", "Dispositivo", "Ubicación", "Hora", "Desconocido"));

        return map;
    }
}
