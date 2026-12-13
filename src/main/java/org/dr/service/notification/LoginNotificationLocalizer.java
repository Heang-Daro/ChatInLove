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

    public record LocalizedLoginAlert(String message, String logoutButtonLabel) {}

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

        return new LocalizedLoginAlert(sb.toString(), t.logoutButtonLabel());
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
                "If this was you, you don't need to do anything.",
                "If this wasn't you, tap below to log out that device and change your password right away.",
                "🚫 Wasn't me — Log out this device"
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
                "ប្រសិនបើនេះជាអ្នក សូមមិនបាច់ធ្វើអ្វីឡើយ។",
                "ប្រសិនបើមិនមែនជាអ្នកទេ សូមចុចប៊ូតុងខាងក្រោមដើម្បីបិទឧបករណ៍នោះចេញ និងប្តូរពាក្យសម្ងាត់ភ្លាម!",
                "🚫 មិនមែនខ្ញុំទេ — បិទឧបករណ៍នេះ"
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
                "如果是您本人操作，无需采取任何措施。",
                "如果不是您本人操作，请立即点击下方按钮退出该设备并修改密码。",
                "🚫 不是我 — 退出该设备"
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
                "Nếu đây là bạn, bạn không cần làm gì cả.",
                "Nếu không phải bạn, hãy nhấn nút bên dưới để đăng xuất thiết bị đó và đổi mật khẩu ngay lập tức.",
                "🚫 Không phải tôi — Đăng xuất thiết bị này"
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
                "ご本人の操作であれば、対応は不要です。",
                "お心当たりがない場合は、下のボタンからその端末をログアウトし、すぐにパスワードを変更してください。",
                "🚫 心当たりがない — この端末をログアウト"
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
                "본인이 로그인한 것이 맞다면 별도 조치가 필요하지 않습니다.",
                "본인이 아니라면 아래 버튼을 눌러 해당 기기를 로그아웃하고 즉시 비밀번호를 변경하세요.",
                "🚫 본인이 아님 — 이 기기 로그아웃"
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
                "Si c'était vous, aucune action n'est requise.",
                "Si ce n'était pas vous, appuyez ci-dessous pour déconnecter cet appareil et changez votre mot de passe immédiatement.",
                "🚫 Ce n'était pas moi — Déconnecter"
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
                "Si fuiste tú, no necesitas hacer nada.",
                "Si no fuiste tú, pulsa abajo para cerrar sesión en ese dispositivo y cambia tu contraseña de inmediato.",
                "🚫 No fui yo — Cerrar sesión"
        ));

        return map;
    }
}
