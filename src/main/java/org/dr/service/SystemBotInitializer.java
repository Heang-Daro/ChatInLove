package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.bot.BotCommandDto;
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
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Automatically provisions (or promotes) the built-in {@code @system_bot} on startup
 * so {@link SystemSocBotService} can push real-time SOC alerts and handle admin commands
 * without manual database seeding.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SystemBotInitializer implements ApplicationRunner {

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.bots.system-soc-bot-username:system_bot}")
    private String systemSocBotUsername = "system_bot";

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        ensureSystemBotProvisioned();
    }

    public void ensureSystemBotProvisioned() {
        Optional<Bot> existingSystem = botRepository.findByIsSystemTrueWithUser();
        if (existingSystem.isPresent()) {
            Bot bot = existingSystem.get();
            if (!bot.isActive()) {
                bot.setActive(true);
                botRepository.save(bot);
                log.info("[SystemBot] Re-activated existing system SOC bot @{}", bot.getBotUser().getUsername());
            }
            return;
        }

        String username = (systemSocBotUsername == null || systemSocBotUsername.isBlank())
                ? "system_bot"
                : systemSocBotUsername.trim().toLowerCase(Locale.ROOT);

        Optional<Bot> byUsername = botRepository.findByBotUsernameIgnoreCase(username);
        if (byUsername.isPresent()) {
            Bot bot = byUsername.get();
            bot.setSystem(true);
            bot.setActive(true);
            if (bot.getCommands() == null || bot.getCommands().isEmpty()) {
                bot.setCommands(defaultCommands());
            }
            botRepository.save(bot);
            log.info("[SystemBot] Promoted existing @{} bot (id={}) to system SOC bot", username, bot.getId());
            return;
        }

        String syntheticEmail = username + "@bot.chatinlove.local";
        User botUser = userRepository.findFirstByUsernameIgnoreCase(username)
                .or(() -> userRepository.findByEmail(syntheticEmail))
                .orElseGet(() -> userRepository.save(User.builder()
                        .username(username)
                        .email(syntheticEmail)
                        .passwordHash(passwordEncoder.encode(UUID.randomUUID().toString()))
                        .role(UserRole.USER)
                        .authProvider("BOT")
                        .isBot(true)
                        .build()));

        if (!botUser.isBot()) {
            botUser.setBot(true);
            botUser = userRepository.save(botUser);
        }

        String rawToken = "cil_sys_" + UUID.randomUUID().toString().replace("-", "");
        Bot systemBot = Bot.builder()
                .botUser(botUser)
                .name("ChatInLove SOC Bot")
                .description("Built-in native SOC & Admin Operations bot")
                .botTokenHash(BotService.hashToken(rawToken))
                .commands(defaultCommands())
                .autoReplyRules(new ArrayList<>())
                .isActive(true)
                .isSystem(true)
                .allowCalls(false)
                .allowVoice(false)
                .allowFiles(false)
                .allowGroupInvite(false)
                .build();
        systemBot = botRepository.save(systemBot);

        log.info("[SystemBot] Provisioned native @{} system SOC bot (botId={})", username, systemBot.getId());
    }

    private static List<BotCommandDto> defaultCommands() {
        return new ArrayList<>(List.of(
                new BotCommandDto("/start", "Open SOC & Admin operations menu"),
                new BotCommandDto("/status", "Live server & user metrics"),
                new BotCommandDto("/soc", "Recent security alerts (24h)"),
                new BotCommandDto("/blocked", "Active banned IPs"),
                new BotCommandDto("/attackers", "Top offending IPs (24h)"),
                new BotCommandDto("/ban", "Ban an IP (/ban <ip> [hours])"),
                new BotCommandDto("/unban", "Unban an IP (/unban <ip>)"),
                new BotCommandDto("/purge", "Purge spam bots (/purge [domain])")
        ));
    }
}
