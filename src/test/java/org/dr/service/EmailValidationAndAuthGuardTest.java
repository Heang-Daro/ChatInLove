package org.dr.service;

import org.dr.controller.AuthController;
import org.dr.exception.GlobalExceptionHandler;
import org.dr.model.SecurityEvent;
import org.dr.repository.BlockedIpRepository;
import org.dr.repository.SecurityEventRepository;
import org.dr.repository.UserRepository;
import org.dr.service.auth.AuthCommand;
import org.dr.service.auth.LocalAuthProviderBridge;
import org.dr.util.EmailValidation;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class EmailValidationAndAuthGuardTest {

    @Autowired private UserRepository userRepository;
    @Autowired private SecurityEventRepository securityEventRepository;
    @Autowired private BlockedIpRepository blockedIpRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private SessionFactory sessionFactory;

    private LocalAuthProviderBridge localBridge;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        SocSecurityService socSecurityService = new SocSecurityService(
                securityEventRepository, blockedIpRepository, userRepository,
                transactionManager, event -> {}
        );
        localBridge = new LocalAuthProviderBridge(
                userRepository,
                new BCryptPasswordEncoder(4),
                socSecurityService
        );

        // Minimal standalone AuthController to test Bean Validation (@Valid) on LoginRequest / RegisterRequest
        AuthController controller = new AuthController(null, null, null, null, null);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    @DisplayName("EmailValidation accepts valid formats and rejects malformed addresses like 00000000@g")
    void strictEmailSyntaxValidation() {
        assertThat(EmailValidation.isValid("sovandarogaming@gmail.com")).isTrue();
        assertThat(EmailValidation.isValid("alice.chen+tag@sub.domain.co.uk")).isTrue();
        assertThat(EmailValidation.isValid("a@b.io")).isTrue();

        assertThat(EmailValidation.isValid("00000000@g")).isFalse();
        assertThat(EmailValidation.isValid("user@gmail")).isFalse();
        assertThat(EmailValidation.isValid("user@.com")).isFalse();
        assertThat(EmailValidation.isValid("user@gmail.")).isFalse();
        assertThat(EmailValidation.isValid("us..er@gmail.com")).isFalse();
        assertThat(EmailValidation.isValid(".user@gmail.com")).isFalse();
        assertThat(EmailValidation.isValid("user @gmail.com")).isFalse();
        assertThat(EmailValidation.isValid("noatsign.com")).isFalse();
        assertThat(EmailValidation.isValid("")).isFalse();
        assertThat(EmailValidation.isValid(null)).isFalse();
    }

    @Test
    @DisplayName("DTO @Valid rejects 00000000@g on /login and /register with 400 BAD_REQUEST before touching service/DB")
    void controllerRejectsMalformedEmailBeforeServiceOrDb() throws Exception {
        Statistics stats = sessionFactory.getStatistics();
        stats.clear();

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"00000000@g\",\"password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("400"))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Invalid email format")));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"bad@g\",\"username\":\"tester\",\"password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("400"))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        assertThat(stats.getPrepareStatementCount()).isZero();
    }

    @Test
    @DisplayName("LocalAuthProviderBridge rejects invalid email with 0 SQL statements and 0 LOGIN_FAILED SOC logs")
    void serviceRejectsMalformedEmailWithZeroDbQueries() {
        Statistics stats = sessionFactory.getStatistics();
        stats.clear();

        assertThatThrownBy(() -> localBridge.authenticate(new AuthCommand(
                "LOCAL", false, "00000000@g", "12345678", null, null, null
        )))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid email format");

        assertThatThrownBy(() -> localBridge.authenticate(new AuthCommand(
                "LOCAL", true, "00000000@g", "12345678", "tester", null, null
        )))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid email format");

        // Zero SQL queries against users, and zero LOGIN_FAILED rows inserted
        assertThat(stats.getPrepareStatementCount()).isZero();
        List<SecurityEvent> events = securityEventRepository.findAll();
        assertThat(events).isEmpty();
    }
}
