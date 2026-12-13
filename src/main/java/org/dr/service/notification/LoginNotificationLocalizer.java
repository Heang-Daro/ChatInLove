package org.dr.service.notification;

import org.dr.dto.bot.AuthActivityAlertEvent;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Formats user-friendly, localized login alert messages and action button labels
 * for all 8 frontend-supported languages ({@link SupportedLanguage}).
 */
public final class LoginNotificationLocalizer {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm");

    public record LocalizedLoginAlert(String message, String confirmButtonLabel, String logoutButtonLabel) {}

    private record Template(
            String title,
            String deviceLabel,
            String methodLabel,
            String locationLabel,
            String timeLabel,
            String methodPassword,
            String methodGoogle,
            String methodApple,
            String footerSafe,
            String footerAlert,
            String confirmButtonLabel,
            String logoutButtonLabel
    ) {}

    private static final Map<SupportedLanguage, Template> TEMPLATES = buildTemplates();

    private LoginNotificationLocalizer() {}

    public static LocalizedLoginAlert format(AuthActivityAlertEvent event, SupportedLanguage language) {
        SupportedLanguage lang = language != null ? language : SupportedLanguage.EN;
        Template t = TEMPLATES.getOrDefault(lang, TEMPLATES.get(SupportedLanguage.EN));

        StringBuilder sb = new StringBuilder();
        sb.append(t.title()).append("\n\n");

        String device = formatDevice(event.deviceType(), event.deviceName());
        if (device != null) {
            sb.append("• ").append(t.deviceLabel()).append(": ").append(device).append("\n");
        }
        String method = formatMethod(event.provider(), t);
        if (method != null) {
            sb.append("• ").append(t.methodLabel()).append(": ").append(method).append("\n");
        }
        String location = formatLocation(event.city(), event.country());
        if (location != null) {
            sb.append("• ").append(t.locationLabel()).append(": ").append(location).append("\n");
        }
        Instant ts = event.occurredAt() != null ? event.occurredAt() : Instant.now();
        String formattedTime = TIME_FORMATTER.withZone(lang.defaultZone()).format(ts)
                + " (" + lang.zoneLabel() + ")";
        sb.append("• ").append(t.timeLabel()).append(": ").append(formattedTime).append("\n\n");

        sb.append(t.footerSafe()).append("\n");
        sb.append(t.footerAlert());

        return new LocalizedLoginAlert(sb.toString(), t.confirmButtonLabel(), t.logoutButtonLabel());
    }

    private static String formatMethod(String provider, Template t) {
        if (provider == null || provider.isBlank()) {
            return null;
        }
        return switch (provider.trim().toUpperCase(Locale.ROOT)) {
            case "LOCAL", "PASSWORD" -> t.methodPassword();
            case "GOOGLE" -> t.methodGoogle();
            case "APPLE" -> t.methodApple();
            default -> provider.trim();
        };
    }

    private static String formatDevice(String deviceType, String deviceName) {
        boolean hasType = deviceType != null && !deviceType.isBlank();
        boolean hasName = deviceName != null && !deviceName.isBlank();
        String friendlyType = hasType ? toTitleCase(deviceType.trim()) : null;
        if (hasName && friendlyType != null) {
            return deviceName.trim() + " (" + friendlyType + ")";
        }
        if (hasName) {
            return deviceName.trim();
        }
        return friendlyType;
    }

    private static String toTitleCase(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String formatLocation(String city, String country) {
        boolean hasCity = city != null && !city.isBlank();
        boolean hasCountry = country != null && !country.isBlank();
        if (hasCity && hasCountry) return city.trim() + ", " + country.trim();
        if (hasCountry) return country.trim();
        if (hasCity) return city.trim();
        return null;
    }

    private static Map<SupportedLanguage, Template> buildTemplates() {
        EnumMap<SupportedLanguage, Template> map = new EnumMap<>(SupportedLanguage.class);

        map.put(SupportedLanguage.EN, new Template(
                "🔐 New Login to Your In Love Account",
                "Device",
                "Sign-in method",
                "Location",
                "Time",
                "Password",
                "Google",
                "Apple",
                "If this was you, you can confirm below or ignore this message.",
                "If this wasn't you, tap \"Not me\" to log out that device and change your password right away.",
                "✅ Yes, it's me",
                "🚫 Not me"
        ));

        map.put(SupportedLanguage.KM, new Template(
                "🔐 មានការចូលប្រើគណនី In Love របស់អ្នកពីឧបករណ៍ថ្មី",
                "ឧបករណ៍",
                "វិធីចូលប្រើ",
                "ទីតាំង",
                "ម៉ោង",
                "ពាក្យសម្ងាត់",
                "Google",
                "Apple",
                "ប្រសិនបើនេះជាអ្នក សូមចុច \"ជាខ្ញុំ\" ឬមិនបាច់ធ្វើអ្វីឡើយ។",
                "ប្រសិនបើមិនមែនជាអ្នកទេ សូមចុច \"មិនមែនខ្ញុំទេ\" ដើម្បីបិទឧបករណ៍នោះចេញ និងប្តូរពាក្យសម្ងាត់ភ្លាម!",
                "✅ បាទ/ចាស ជាខ្ញុំ",
                "🚫 មិនមែនខ្ញុំទេ"
        ));

        map.put(SupportedLanguage.ZH, new Template(
                "🔐 您的 In Love 账号有新设备登录",
                "设备",
                "登录方式",
                "地点",
                "时间",
                "密码",
                "Google",
                "Apple",
                "如果是您本人操作，可点击确认或忽略此消息。",
                "如果不是您本人操作，请立即点击“不是我”退出该设备并修改密码。",
                "✅ 是我本人",
                "🚫 不是我"
        ));

        map.put(SupportedLanguage.VI, new Template(
                "🔐 Phát hiện đăng nhập mới vào tài khoản In Love",
                "Thiết bị",
                "Phương thức",
                "Vị trí",
                "Thời gian",
                "Mật khẩu",
                "Google",
                "Apple",
                "Nếu đây là bạn, hãy nhấn xác nhận hoặc bỏ qua tin nhắn này.",
                "Nếu không phải bạn, hãy nhấn \"Không phải tôi\" để đăng xuất thiết bị đó và đổi mật khẩu ngay.",
                "✅ Đúng là tôi",
                "🚫 Không phải tôi"
        ));

        map.put(SupportedLanguage.JA, new Template(
                "🔐 In Love アカウントへの新しいログイン",
                "端末",
                "ログイン方法",
                "場所",
                "日時",
                "パスワード",
                "Google",
                "Apple",
                "ご本人の操作であれば、確認を押すかこのまま無視して問題ありません。",
                "お心当たりがない場合は「心当たりがない」を押してその端末をログアウトし、すぐにパスワードを変更してください。",
                "✅ 本人です",
                "🚫 心当たりがない"
        ));

        map.put(SupportedLanguage.KO, new Template(
                "🔐 In Love 계정에 새로운 로그인이 감지되었습니다",
                "기기",
                "로그인 방식",
                "위치",
                "시간",
                "비밀번호",
                "Google",
                "Apple",
                "본인이 로그인한 것이 맞다면 확인을 누르거나 무시하셔도 됩니다.",
                "본인이 아니라면 \"본인이 아님\"을 눌러 해당 기기를 로그아웃하고 즉시 비밀번호를 변경하세요.",
                "✅ 본인입니다",
                "🚫 본인이 아님"
        ));

        map.put(SupportedLanguage.FR, new Template(
                "🔐 Nouvelle connexion à votre compte In Love",
                "Appareil",
                "Méthode",
                "Lieu",
                "Heure",
                "Mot de passe",
                "Google",
                "Apple",
                "Si c'était vous, vous pouvez confirmer ci-dessous ou ignorer ce message.",
                "Si ce n'était pas vous, appuyez sur « Ce n'est pas moi » pour déconnecter cet appareil et changez votre mot de passe.",
                "✅ Oui, c'est moi",
                "🚫 Ce n'est pas moi"
        ));

        map.put(SupportedLanguage.ES, new Template(
                "🔐 Nuevo inicio de sesión en tu cuenta de In Love",
                "Dispositivo",
                "Método",
                "Ubicación",
                "Hora",
                "Contraseña",
                "Google",
                "Apple",
                "Si fuiste tú, puedes confirmarlo abajo o ignorar este mensaje.",
                "Si no fuiste tú, pulsa \"No fui yo\" para cerrar sesión en ese dispositivo y cambia tu contraseña de inmediato.",
                "✅ Sí, fui yo",
                "🚫 No fui yo"
        ));

        return map;
    }
}
