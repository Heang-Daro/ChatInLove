package org.dr.service;

import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.dr.repository.BotRepository;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class SystemBotInitializerTest {

    @Autowired private BotRepository botRepository;
    @Autowired private UserRepository userRepository;

    @Test
    void ensureSystemBotProvisioned_createsAndIsIdempotent() {
        SystemBotInitializer initializer = new SystemBotInitializer(
                botRepository, userRepository, new BCryptPasswordEncoder(4));

        initializer.ensureSystemBotProvisioned();

        Optional<Bot> found = botRepository.findByIsSystemTrueWithUser();
        assertThat(found).isPresent();
        Bot bot = found.get();
        assertThat(bot.isSystem()).isTrue();
        assertThat(bot.isActive()).isTrue();
        assertThat(bot.getBotUser().getUsername()).isEqualTo("system_bot");
        assertThat(bot.getBotUser().isBot()).isTrue();
        assertThat(bot.getCommands()).isNotEmpty();

        long countAfterFirst = botRepository.count();
        initializer.ensureSystemBotProvisioned();
        assertThat(botRepository.count()).isEqualTo(countAfterFirst);
    }

    @Test
    void ensureSystemBotProvisioned_promotesExistingSystemBotRecord() {
        User existingUser = userRepository.save(User.builder()
                .username("system_bot")
                .email("system_bot@bot.chatinlove.local")
                .passwordHash("hash")
                .role(UserRole.USER)
                .authProvider("BOT")
                .isBot(true)
                .build());
        Bot existingBot = botRepository.save(Bot.builder()
                .botUser(existingUser)
                .name("Old System Bot")
                .botTokenHash(BotService.hashToken("cil_existing"))
                .isActive(false)
                .isSystem(false)
                .build());

        SystemBotInitializer initializer = new SystemBotInitializer(
                botRepository, userRepository, new BCryptPasswordEncoder(4));
        initializer.ensureSystemBotProvisioned();

        Bot promoted = botRepository.findByIdWithUser(existingBot.getId()).orElseThrow();
        assertThat(promoted.isSystem()).isTrue();
        assertThat(promoted.isActive()).isTrue();
    }
}
