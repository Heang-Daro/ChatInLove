package org.dr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.dr.controller.PublicProfileController;
import org.dr.dto.response.SharedProfileResponse;
import org.dr.exception.GlobalExceptionHandler;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Iterator;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class SharedProfileIntegrationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private TestEntityManager entityManager;

    private SharedProfileService sharedProfileService;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        sharedProfileService = new SharedProfileService(userRepository, new StorageUrlService());
        PublicProfileController controller = new PublicProfileController(sharedProfileService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("GET /api/public/profiles/shared/{shareToken} returns ONLY public-safe fields and no PII")
    void lookupByShareTokenReturnsOnlyPublicSafeFields() throws Exception {
        User alice = entityManager.persist(User.builder()
                .username("alice_love")
                .email("alice.private@example.com")
                .passwordHash("super-secret-bcrypt-hash")
                .role(UserRole.ADMIN)
                .displayName("Alice Chen")
                .bio("Coffee & travel")
                .profileImageUrl("/uploads/alice-avatar.jpg")
                .foregroundImageUrl("/uploads/alice-banner.jpg")
                .fcmToken("secret-fcm-token")
                .shareToken("tok_alice_99")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();

        MvcResult result = mockMvc.perform(get("/api/public/profiles/shared/tok_alice_99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(alice.getId()))
                .andExpect(jsonPath("$.username").value("alice_love"))
                .andExpect(jsonPath("$.displayName").value("Alice Chen"))
                .andExpect(jsonPath("$.avatarUrl").value("/uploads/alice-avatar.jpg"))
                .andExpect(jsonPath("$.foregroundUrl").value("/uploads/alice-banner.jpg"))
                .andExpect(jsonPath("$.bio").value("Coffee & travel"))
                .andExpect(jsonPath("$.shareToken").value("tok_alice_99"))
                .andReturn();

        // Strictly verify NO sensitive fields are serialized
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        Set<String> fieldNames = new HashSet<>();
        Iterator<String> it = json.fieldNames();
        while (it.hasNext()) {
            fieldNames.add(it.next());
        }
        assertThat(fieldNames).containsExactlyInAnyOrder(
                "userId", "username", "displayName", "avatarUrl", "foregroundUrl", "bio", "shareToken"
        );
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("alice.private@example.com")
                .doesNotContain("super-secret-bcrypt-hash")
                .doesNotContain("secret-fcm-token")
                .doesNotContain("ADMIN");
    }

    @Test
    @DisplayName("Falls back to case-insensitive username lookup and defaults displayName/shareToken for legacy users")
    void fallbackToUsernameLookup() throws Exception {
        User bob = entityManager.persist(User.builder()
                .username("BobLegacy")
                .email("bob@chatinlove.test")
                .passwordHash("hash")
                .role(UserRole.USER)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        entityManager.flush();

        // Simulate a legacy row whose share_token column is NULL in PostgreSQL
        entityManager.getEntityManager()
                .createQuery("UPDATE User u SET u.shareToken = NULL WHERE u.id = :id")
                .setParameter("id", bob.getId())
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();

        mockMvc.perform(get("/api/public/profiles/shared/boblegacy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(bob.getId()))
                .andExpect(jsonPath("$.username").value("BobLegacy"))
                .andExpect(jsonPath("$.displayName").value("BobLegacy"))
                .andExpect(jsonPath("$.shareToken").value("BobLegacy"));
    }

    @Test
    @DisplayName("Returns 404 Not Found when shareToken or username does not exist")
    void returns404WhenNotFound() throws Exception {
        mockMvc.perform(get("/api/public/profiles/shared/does_not_exist_123"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("404"))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("Auto-generates URL-safe shareToken on new users and allows token rotation")
    void autoGeneratesAndRegeneratesShareToken() {
        User carol = entityManager.persist(User.builder()
                .username("carol_share")
                .email("carol@chatinlove.test")
                .passwordHash("hash")
                .role(UserRole.USER)
                .build());
        entityManager.flush();

        assertThat(carol.getShareToken()).isNotBlank().matches("^[A-Za-z0-9_-]+$");
        String firstToken = carol.getShareToken();

        SharedProfileResponse rotated = sharedProfileService.regenerateShareToken(carol.getId());
        assertThat(rotated.shareToken()).isNotBlank().isNotEqualTo(firstToken);
        assertThat(sharedProfileService.getSharedProfile(rotated.shareToken()).userId()).isEqualTo(carol.getId());
    }
}
