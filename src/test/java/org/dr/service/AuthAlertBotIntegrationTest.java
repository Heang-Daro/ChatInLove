package org.dr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dr.dto.response.MessageResponse;
import org.dr.model.Bot;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.dr.repository.BotRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:auth_alert_bot_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-auth-alert-bot-test-secret-key-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.bots.auth-alert-bot-token=cil_bot_test_auth_alert_token_123",
        "app.security.admin-emails=admin-alert@chatinlove.test",
        "app.security.whitelist-ips=127.0.0.1,198.51.100.77"
})
@AutoConfigureMockMvc
class AuthAlertBotIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private BotRepository botRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @SpyBean private SimpMessagingTemplate messagingTemplate;

    private User botOwner;
    private User alertBotUser;

    @BeforeEach
    void setUp() {
        botOwner = userRepository.findByEmail("admin-alert@chatinlove.test").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("admin-alert@chatinlove.test")
                        .username("owner_admin")
                        .passwordHash(passwordEncoder.encode("OwnerPass123!"))
                        .role(UserRole.ADMIN)
                        .authProvider("LOCAL")
                        .build()));

        alertBotUser = userRepository.findByEmail("auth_alert_bot@bot.chatinlove.local").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("auth_alert_bot@bot.chatinlove.local")
                        .username("auth_alert_bot")
                        .passwordHash(passwordEncoder.encode("BotPass123!"))
                        .role(UserRole.USER)
                        .authProvider("BOT")
                        .isBot(true)
                        .ownerId(botOwner.getId())
                        .build()));

        String tokenHash = BotService.hashToken("cil_bot_test_auth_alert_token_123");
        if (!botRepository.existsByBotTokenHash(tokenHash)) {
            botRepository.save(Bot.builder()
                    .botUser(alertBotUser)
                    .name("Auth Alert Bot")
                    .description("Sends register and login notifications")
                    .botTokenHash(tokenHash)
                    .isActive(true)
                    .build());
        }
    }

    @Test
    @DisplayName("Register and Login send real-time bot alert messages via configured bot token without leaking secrets")
    void registerAndLoginSendAlertMessageViaConfiguredBot() throws Exception {
        // 1. Register new account -> bot notifies owner/admin asynchronously
        mockMvc.perform(post("/api/auth/register")
                        .header("X-Forwarded-For", "198.51.100.77")
                        .header("X-Device-Name", "Pixel 9 Pro")
                        .header("X-Device-Type", "ANDROID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "newuser@chatinlove.test",
                                  "username": "new_daro",
                                  "password": "SuperSecretUserPwd123!"
                                }
                                """))
                .andExpect(status().isCreated());

        verify(messagingTemplate, timeout(5000).atLeastOnce())
                .convertAndSendToUser(
                        eq(botOwner.getId()),
                        eq("/queue/conversations"),
                        argThat((Object payload) -> payload instanceof MessageResponse msg
                                && msg.senderId().equals(alertBotUser.getId())
                                && msg.content().contains("New Account Registered")
                                && msg.content().contains("newuser@chatinlove.test")
                                && msg.content().contains("new_daro")
                                && msg.content().contains("198.51.100.77")
                                && msg.content().contains("ANDROID")
                                && !msg.content().contains("SuperSecretUserPwd123!")));

        // 2. Successful login -> bot sends login alert
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.77")
                        .header("X-Device-Name", "Chrome Desktop")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "newuser@chatinlove.test",
                                  "password": "SuperSecretUserPwd123!"
                                }
                                """))
                .andExpect(status().isOk());

        verify(messagingTemplate, timeout(5000).atLeastOnce())
                .convertAndSendToUser(
                        eq(botOwner.getId()),
                        eq("/queue/conversations"),
                        argThat((Object payload) -> payload instanceof MessageResponse msg
                                && msg.senderId().equals(alertBotUser.getId())
                                && msg.content().contains("Account Login")
                                && msg.content().contains("newuser@chatinlove.test")
                                && !msg.content().contains("SuperSecretUserPwd123!")));

        // 3. Failed login -> must NOT trigger Account Login alert
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.77")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "newuser@chatinlove.test",
                                  "password": "WrongPassword!"
                                }
                                """))
                .andExpect(status().isUnauthorized());

        List<Message> botMessages = messageRepository.findAll().stream()
                .filter(m -> m.getSender().getId().equals(alertBotUser.getId()))
                .toList();
        assertThat(botMessages).hasSize(2);
    }
}
