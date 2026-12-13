package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.dr.repository.BotRepository;
import org.dr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Automatically provisions the official {@code In Love} system notification account
 * on startup with the In Love logo and read-only conversation permissions (SRP).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class InLoveOfficialBotInitializer implements ApplicationRunner {

    public static final String OFFICIAL_USERNAME = "In Love";
    public static final String OFFICIAL_LEGACY_USERNAME = "in_love";
    public static final String OFFICIAL_DISPLAY_NAME = "In Love";
    public static final String DEFAULT_LOGO_URL = "/dashboard/assets/inlove-official-512.png";

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.bots.official-logo-url:/dashboard/assets/inlove-official-512.png}")
    private String officialLogoUrl = DEFAULT_LOGO_URL;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        ensureOfficialBotProvisioned();
    }

    public Bot ensureOfficialBotProvisioned() {
        String logo = (officialLogoUrl == null || officialLogoUrl.isBlank())
                ? DEFAULT_LOGO_URL
                : officialLogoUrl.trim();

        Optional<Bot> existingOfficial = botRepository.findByIsOfficialTrueWithUser();
        if (existingOfficial.isPresent()) {
            Bot bot = existingOfficial.get();
            boolean changed = false;
            if (!bot.isActive()) {
                bot.setActive(true);
                changed = true;
            }
            if (bot.isAllowUserMessages() || bot.isAllowCalls() || bot.isAllowVoice()
                    || bot.isAllowFiles() || bot.isAllowGroupInvite()) {
                bot.setAllowUserMessages(false);
                bot.setAllowCalls(false);
                bot.setAllowVoice(false);
                bot.setAllowFiles(false);
                bot.setAllowGroupInvite(false);
                changed = true;
            }
            if (!OFFICIAL_DISPLAY_NAME.equals(bot.getName())) {
                bot.setName(OFFICIAL_DISPLAY_NAME);
                changed = true;
            }
            User u = bot.getBotUser();
            if (u != null && (!OFFICIAL_USERNAME.equals(u.getUsername())
                    || !logo.equals(u.getProfileImageUrl())
                    || !OFFICIAL_DISPLAY_NAME.equals(u.getDisplayName()))) {
                u.setUsername(OFFICIAL_USERNAME);
                u.setProfileImageUrl(logo);
                u.setDisplayName(OFFICIAL_DISPLAY_NAME);
                userRepository.save(u);
            }
            if (changed) {
                bot = botRepository.save(bot);
            }
            return bot;
        }

        Optional<Bot> byUsername = botRepository.findByBotUsernameIgnoreCase(OFFICIAL_USERNAME)
                .or(() -> botRepository.findByBotUsernameIgnoreCase(OFFICIAL_LEGACY_USERNAME));
        if (byUsername.isPresent()) {
            Bot bot = byUsername.get();
            bot.setOfficial(true);
            bot.setActive(true);
            bot.setName(OFFICIAL_DISPLAY_NAME);
            bot.setAllowUserMessages(false);
            bot.setAllowCalls(false);
            bot.setAllowVoice(false);
            bot.setAllowFiles(false);
            bot.setAllowGroupInvite(false);
            User u = bot.getBotUser();
            if (u != null) {
                u.setBot(true);
                u.setUsername(OFFICIAL_USERNAME);
                u.setDisplayName(OFFICIAL_DISPLAY_NAME);
                u.setProfileImageUrl(logo);
                userRepository.save(u);
            }
            bot = botRepository.save(bot);
            log.info("[OfficialBot] Promoted {} to official In Love system notification account", OFFICIAL_USERNAME);
            return bot;
        }

        String syntheticEmail = OFFICIAL_LEGACY_USERNAME + "@system.inlove.local";
        User botUser = userRepository.findFirstByUsernameIgnoreCase(OFFICIAL_USERNAME)
                .or(() -> userRepository.findFirstByUsernameIgnoreCase(OFFICIAL_LEGACY_USERNAME))
                .or(() -> userRepository.findByEmail(syntheticEmail))
                .orElseGet(() -> userRepository.save(User.builder()
                        .username(OFFICIAL_USERNAME)
                        .email(syntheticEmail)
                        .passwordHash(passwordEncoder.encode(UUID.randomUUID().toString()))
                        .role(UserRole.USER)
                        .authProvider("SYSTEM")
                        .isBot(true)
                        .displayName(OFFICIAL_DISPLAY_NAME)
                        .profileImageUrl(logo)
                        .build()));

        if (!botUser.isBot() || !OFFICIAL_USERNAME.equals(botUser.getUsername())
                || !logo.equals(botUser.getProfileImageUrl())
                || !OFFICIAL_DISPLAY_NAME.equals(botUser.getDisplayName())) {
            botUser.setBot(true);
            botUser.setUsername(OFFICIAL_USERNAME);
            botUser.setDisplayName(OFFICIAL_DISPLAY_NAME);
            botUser.setProfileImageUrl(logo);
            botUser = userRepository.save(botUser);
        }

        String rawToken = "cil_official_" + UUID.randomUUID().toString().replace("-", "");
        Bot officialBot = Bot.builder()
                .botUser(botUser)
                .name(OFFICIAL_DISPLAY_NAME)
                .description("Official In Love security & system notifications")
                .botTokenHash(BotService.hashToken(rawToken))
                .commands(new ArrayList<>())
                .autoReplyRules(new ArrayList<>())
                .isActive(true)
                .isSystem(false)
                .isOfficial(true)
                .allowUserMessages(false)
                .allowCalls(false)
                .allowVoice(false)
                .allowFiles(false)
                .allowGroupInvite(false)
                .build();
        officialBot = botRepository.save(officialBot);

        log.info("[OfficialBot] Provisioned official '{}' system notification account (botId={})",
                OFFICIAL_DISPLAY_NAME, officialBot.getId());
        return officialBot;
    }
}
