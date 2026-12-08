package org.dr.security;

import org.dr.model.DeviceSession;
import org.dr.model.SecurityEvent;
import org.dr.model.User;
import org.dr.model.enums.DeviceType;
import org.dr.model.enums.UserRole;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.SecurityEventRepository;
import org.dr.repository.UserRepository;
import org.dr.service.JwtService;
import org.dr.service.SocSecurityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:security_hardening_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-security-test-secret-key-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.security.admin-emails=bootstrapped-admin@chatinlove.test",
        "app.security.admin-allowed-origins=https://chartinlovebackend.onrender.com",
        "app.security.cors-allowed-origins=https://frontend.chatinlove.test,https://chartinlovebackend.onrender.com"
})
@AutoConfigureMockMvc
class SecurityHardeningTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private DeviceSessionRepository deviceSessionRepository;
    @Autowired private SecurityEventRepository securityEventRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;
    @Autowired private SocSecurityService socSecurityService;

    private String adminAccessToken;
    private String regularUserAccessToken;
    private String bootstrappedAdminAccessToken;
    private User regularUser;

    @BeforeEach
    void setUp() {
        securityEventRepository.deleteAll();

        User admin = userRepository.findByEmail("admin@chatinlove.test").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("admin@chatinlove.test")
                        .username("sec_admin")
                        .passwordHash(passwordEncoder.encode("AdminPass123!"))
                        .role(UserRole.ADMIN)
                        .authProvider("LOCAL")
                        .build()));

        regularUser = userRepository.findByEmail("member@chatinlove.test").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("member@chatinlove.test")
                        .username("sec_member")
                        .passwordHash(passwordEncoder.encode("MemberPass123!"))
                        .role(UserRole.USER)
                        .authProvider("LOCAL")
                        .build()));

        User bootstrappedAdmin = userRepository.findByEmail("bootstrapped-admin@chatinlove.test").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("bootstrapped-admin@chatinlove.test")
                        .username("boot_admin")
                        .passwordHash(passwordEncoder.encode("BootPass123!"))
                        .role(UserRole.USER) // Intentionally USER in DB; ADMIN_EMAILS must auto-promote
                        .authProvider("LOCAL")
                        .build()));

        adminAccessToken = issueAccessToken(admin);
        regularUserAccessToken = issueAccessToken(regularUser);
        bootstrappedAdminAccessToken = issueAccessToken(bootstrappedAdmin);
    }

    private String issueAccessToken(User user) {
        DeviceSession session = deviceSessionRepository.save(DeviceSession.builder()
                .user(user)
                .deviceName("TestDevice")
                .deviceType(DeviceType.WEB)
                .ipAddress("127.0.0.1")
                .userAgent("JUnit")
                .lastActiveAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .refreshTokenHash("hash-" + user.getId())
                .revoked(false)
                .build());
        return jwtService.generateAccessToken(user.getId(), session.getId());
    }

    @Test
    @DisplayName("1. Security headers (CSP, HSTS, X-Frame-Options, XCTO, Referrer-Policy) are always present")
    void securityHeadersAreEnforced() throws Exception {
        mockMvc.perform(get("/health").header("X-Forwarded-For", "198.51.100.10"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andExpect(header().string("Strict-Transport-Security", containsString("max-age=31536000")))
                .andExpect(header().string("Strict-Transport-Security", containsString("includeSubDomains")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")));
    }

    @Test
    @DisplayName("2. RBAC enforces ROLE_ADMIN on /api/admin/**, /api/soc/**, /api/dashboard/** and auto-promotes ADMIN_EMAILS")
    void adminEndpointsRequireRoleAdmin() throws Exception {
        // Unauthenticated -> 401
        mockMvc.perform(get("/api/admin/database/overview").header("X-Forwarded-For", "198.51.100.11"))
                .andExpect(status().isUnauthorized());

        // Regular USER -> 403 FORBIDDEN by Spring Security + SOC audit logged
        mockMvc.perform(get("/api/admin/database/overview")
                        .header("X-Forwarded-For", "198.51.100.11")
                        .header("Authorization", "Bearer " + regularUserAccessToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        List<SecurityEvent> events = securityEventRepository.findAll();
        assertThat(events).anyMatch(e -> "UNAUTHORIZED_ADMIN_ACCESS".equals(e.getEventType()));

        // Regular USER on /api/soc/summary -> 403 FORBIDDEN
        mockMvc.perform(get("/api/soc/summary")
                        .header("X-Forwarded-For", "198.51.100.11")
                        .header("Authorization", "Bearer " + regularUserAccessToken))
                .andExpect(status().isForbidden());

        // Explicit ADMIN -> 200 OK
        mockMvc.perform(get("/api/soc/summary")
                        .header("X-Forwarded-For", "198.51.100.11")
                        .header("Authorization", "Bearer " + adminAccessToken))
                .andExpect(status().isOk());

        // Bootstrapped ADMIN_EMAILS user -> promoted automatically and allowed 200 OK
        mockMvc.perform(get("/api/soc/summary")
                        .header("X-Forwarded-For", "198.51.100.11")
                        .header("Authorization", "Bearer " + bootstrappedAdminAccessToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("3. Admin CORS strictly allows configured origin and blocks arbitrary origins")
    void adminCorsRejectsUnknownOrigin() throws Exception {
        // Allowed admin origin succeeds
        mockMvc.perform(options("/api/admin/database/overview")
                        .header("Origin", "https://chartinlovebackend.onrender.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://chartinlovebackend.onrender.com"));

        // Untrusted origin on admin endpoint is rejected (403 Invalid CORS request, no wildcard)
        mockMvc.perform(options("/api/admin/database/overview")
                        .header("Origin", "https://untrusted-origin.invalid")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));

        // App frontend origin is allowed on regular /api/** but NOT on /api/admin/**
        mockMvc.perform(options("/api/auth/oauth-config")
                        .header("Origin", "https://frontend.chatinlove.test")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://frontend.chatinlove.test"));

        mockMvc.perform(options("/api/soc/summary")
                        .header("Origin", "https://frontend.chatinlove.test")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("4. Login endpoint enforces max 5 attempts/minute per IP (6th returns 429 + Retry-After)")
    void loginRateLimitEnforcesFivePerMinute() throws Exception {
        String testIp = "198.51.100.55";
        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", testIp)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"nobody" + i + "@chatinlove.test\",\"password\":\"WrongPass123!\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // 6th login request within 60 seconds -> 429 TOO_MANY_REQUESTS
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", testIp)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody6@chatinlove.test\",\"password\":\"WrongPass123!\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));
    }

    @Test
    @DisplayName("5. Account lockout triggers after 5 failed login attempts and locks for 15 minutes")
    void accountLockoutAfterFiveFailedAttempts() {
        String email = "locktarget@chatinlove.test";
        socSecurityService.recordSuccessfulLogin(email);
        assertThat(socSecurityService.isLoginAccountLocked(email)).isFalse();

        for (int i = 1; i <= 4; i++) {
            socSecurityService.recordFailedLogin(email, "198.51.100." + i, "JUnit");
            assertThat(socSecurityService.isLoginAccountLocked(email)).isFalse();
        }

        // 5th failure locks the account for 15 minutes
        socSecurityService.recordFailedLogin(email, "198.51.100.5", "JUnit");
        assertThat(socSecurityService.isLoginAccountLocked(email)).isTrue();

        List<SecurityEvent> events = securityEventRepository.findAll();
        assertThat(events).anyMatch(e ->
                "AUTH_BRUTE_FORCE".equals(e.getEventType())
                        && email.equals(e.getEmail())
                        && e.getDetails().contains("15m"));
    }

    @Test
    @DisplayName("6. @Valid DTO validation rejects invalid IP / negative duration on /api/soc/block-ip and logs admin login audit")
    void socInputValidationAndAdminAudit() throws Exception {
        // Invalid IP characters rejected by @Valid BlockIpRequest -> 400 BAD_REQUEST
        mockMvc.perform(post("/api/soc/block-ip")
                        .header("X-Forwarded-For", "198.51.100.90")
                        .header("Authorization", "Bearer " + adminAccessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ipAddress\":\"invalid ip!\",\"durationHours\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Admin login records ADMIN_LOGIN_SUCCESS audit event
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.91")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@chatinlove.test\",\"password\":\"AdminPass123!\"}"))
                .andExpect(status().isOk());

        assertThat(securityEventRepository.findAll())
                .anyMatch(e -> "ADMIN_LOGIN_SUCCESS".equals(e.getEventType())
                        && "admin@chatinlove.test".equals(e.getEmail()));

        // Refresh token endpoint rejects an access token (must be refresh token)
        mockMvc.perform(post("/api/auth/refresh")
                        .header("X-Forwarded-For", "198.51.100.92")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + adminAccessToken + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("7. Dashboard serves unified login-style app icons, web manifest, and /favicon.ico")
    void dashboardAppIconsAndManifestAreAccessible() throws Exception {
        mockMvc.perform(get("/favicon.ico"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/dashboard/assets/app-icon-64.png"));

        mockMvc.perform(get("/dashboard/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/dashboard/assets/app-icon-64.png")))
                .andExpect(content().string(containsString("/dashboard/assets/app-icon-192.png")))
                .andExpect(content().string(containsString("/dashboard/manifest.webmanifest")));

        mockMvc.perform(get("/dashboard/manifest.webmanifest"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/dashboard/assets/app-icon-192.png")))
                .andExpect(content().string(containsString("/dashboard/assets/app-icon-512.png")));

        mockMvc.perform(get("/dashboard/assets/app-icon-64.png")).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard/assets/app-icon-192.png")).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard/assets/app-icon-512.png")).andExpect(status().isOk());
    }
}
