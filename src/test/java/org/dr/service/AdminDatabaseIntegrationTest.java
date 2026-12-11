package org.dr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.dr.controller.AdminDatabaseController;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.dr.repository.BlockedIpRepository;
import org.dr.repository.SecurityEventRepository;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class AdminDatabaseIntegrationTest {

    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private SecurityEventRepository securityEventRepository;
    @Autowired private BlockedIpRepository blockedIpRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TestEntityManager entityManager;

    private AdminDatabaseService adminDatabaseService;
    private AdminDatabaseController controller;
    private User adminUser;
    private User regularUser;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());

        SocSecurityService socSecurityService = new SocSecurityService(
                securityEventRepository, blockedIpRepository, userRepository,
                transactionManager, event -> {}
        );
        adminDatabaseService = new AdminDatabaseService(
                dataSource, jdbcTemplate, socSecurityService, objectMapper
        );
        controller = new AdminDatabaseController(adminDatabaseService, socSecurityService);

        adminUser = entityManager.persist(User.builder()
                .username("daro_admin")
                .email("admin@chatinlove.test")
                .passwordHash("$2a$10$secretHashMustNeverLeak")
                .fcmToken("fcm_secret_token_1234567890")
                .role(UserRole.ADMIN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        regularUser = entityManager.persist(User.builder()
                .username("alice_user")
                .email("alice@chatinlove.test")
                .passwordHash("$2a$10$anotherSecretHash")
                .role(UserRole.USER)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();
    }

    @Test
    @DisplayName("Parses Flyway V1..V18 migrations and maps affected tables accurately")
    @SuppressWarnings("unchecked")
    void overviewParsesMigrationsAndMapsTables() {
        Map<String, Object> overview = adminDatabaseService.getDatabaseOverview();
        Map<String, Object> summary = (Map<String, Object>) overview.get("summary");
        List<Map<String, Object>> migrations = (List<Map<String, Object>>) overview.get("migrations");
        List<Map<String, Object>> tables = (List<Map<String, Object>>) overview.get("tables");

        assertThat((int) summary.get("migrationCount")).isGreaterThanOrEqualTo(20);
        assertThat(summary.get("latestMigrationVersion")).isEqualTo("V20");

        // Verify V17 maps to bots, users, messages
        Map<String, Object> v17 = migrations.stream()
                .filter(m -> "V17".equals(m.get("version")))
                .findFirst().orElseThrow();
        assertThat((List<String>) v17.get("createdTables")).contains("bots");
        assertThat((List<String>) v17.get("alteredTables")).contains("users", "messages");

        // Verify V19 maps to media_objects, media_upload_sessions, messages
        Map<String, Object> v19 = migrations.stream()
                .filter(m -> "V19".equals(m.get("version")))
                .findFirst().orElseThrow();
        assertThat((List<String>) v19.get("createdTables")).contains("media_objects");
        assertThat((List<String>) v19.get("alteredTables")).contains("media_upload_sessions", "messages");

        // Verify users table carries V1, V17, V18 in its migrationVersions list
        Map<String, Object> usersTable = tables.stream()
                .filter(t -> "users".equals(t.get("tableName")))
                .findFirst().orElseThrow();
        assertThat((Long) usersTable.get("rowCount")).isEqualTo(2L);
        assertThat((List<String>) usersTable.get("migrationVersions")).contains("V1", "V17", "V18");
    }

    @Test
    @DisplayName("Browses table rows with search filter, redacts sensitive columns, and blocks SQL injection")
    @SuppressWarnings("unchecked")
    void browseRowsSearchRedactAndRejectUnsafeTableNames() {
        Map<String, Object> page = adminDatabaseService.getTableData("users", 0, 25, "alice_user", null, "desc");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");

        assertThat((Long) page.get("totalRows")).isEqualTo(1L);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("username")).isEqualTo("alice_user");
        assertThat(rows.get(0).get("password_hash")).isEqualTo("***REDACTED***");

        // SQL injection & unknown table rejected
        assertThatThrownBy(() -> adminDatabaseService.getTableData("users; DROP TABLE users", 0, 10, null, null, "desc"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> adminDatabaseService.getTableData("non_existent_table", 0, 10, null, null, "desc"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("Exports CSV & JSON with redacted secrets and enforces ADMIN access on controller")
    void exportsCsvJsonAndEnforcesAdminAccess() {
        // Non-admin blocked with 403
        ResponseEntity<Object> forbidden = controller.getOverview(regularUser, new MockHttpServletRequest());
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Unauthenticated blocked with 401
        ResponseEntity<Object> unauth = controller.getOverview(null, new MockHttpServletRequest());
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Admin CSV export
        AdminDatabaseService.ExportPayload csv = adminDatabaseService.exportTableData(
                "users", "csv", null, 100, adminUser.getEmail(), "127.0.0.1");
        String csvText = new String(csv.content(), StandardCharsets.UTF_8);
        assertThat(csv.filename()).startsWith("users_").endsWith(".csv");
        assertThat(csvText).contains("daro_admin", "alice_user", "***REDACTED***");
        assertThat(csvText).doesNotContain("$2a$10$secretHashMustNeverLeak");
        assertThat(csvText).contains("fcm_secr***");

        // Admin JSON export
        AdminDatabaseService.ExportPayload json = adminDatabaseService.exportTableData(
                "users", "json", "daro_admin", 100, adminUser.getEmail(), "127.0.0.1");
        String jsonText = new String(json.content(), StandardCharsets.UTF_8);
        assertThat(json.filename()).startsWith("users_").endsWith(".json");
        assertThat(jsonText).contains("\"table\" : \"users\"", "\"rowCount\" : 1", "daro_admin");
        assertThat(jsonText).doesNotContain("$2a$10$secretHashMustNeverLeak");
    }
}
