package org.dr.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/**
 * Initializes the Firebase Admin SDK ({@link FirebaseApp}) securely on startup.
 *
 * Credential resolution order:
 * 1. {@code FIREBASE_SERVICE_ACCOUNT} or {@code FIREBASE_CREDENTIALS_JSON} env var / {@code app.firebase.credentials-json}
 * 2. {@code GOOGLE_APPLICATION_CREDENTIALS} env var (file path)
 * 3. Render Secret File {@code /etc/secrets/serviceAccountKey.json} or {@code /etc/secrets/firebase-service-account.json}
 * 4. Local fallback {@code app.firebase.key} (default: {@code classpath:firebase-service-account.json}, gitignored)
 */
@Configuration
@Slf4j
public class FirebaseConfig {

    private static final String RENDER_SECRET_PATH = "/etc/secrets/serviceAccountKey.json";
    private static final String RENDER_SECRET_NO_EXT_PATH = "/etc/secrets/serviceAccountKey";
    private static final String RENDER_SECRET_ALT_PATH = "/etc/secrets/firebase-service-account.json";

    @Value("${app.firebase.credentials-json:}")
    private String credentialsJson;

    @Value("${app.firebase.key:classpath:firebase-service-account.json}")
    private String firebaseKeyLocation;

    @Value("${app.firebase.project-id:}")
    private String projectId;

    @Value("${app.firebase.storage-bucket:}")
    private String storageBucket;

    @PostConstruct
    public void init() {
        if (!FirebaseApp.getApps().isEmpty()) {
            log.debug("[Firebase] FirebaseApp already initialized");
            return;
        }

        try (InputStream credentialsStream = resolveCredentialsStream()) {
            if (credentialsStream == null) {
                log.error("[Firebase] No Firebase credentials found (checked FIREBASE_SERVICE_ACCOUNT, "
                        + "FIREBASE_CREDENTIALS_JSON, GOOGLE_APPLICATION_CREDENTIALS, {}, {}, and {}). "
                        + "FCM push notifications are DISABLED.",
                        RENDER_SECRET_PATH, RENDER_SECRET_ALT_PATH, firebaseKeyLocation);
                return;
            }

            FirebaseOptions.Builder builder = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(credentialsStream));

            if (projectId != null && !projectId.isBlank()) {
                builder.setProjectId(projectId.trim());
            }
            if (storageBucket != null && !storageBucket.isBlank()) {
                builder.setStorageBucket(storageBucket.trim());
            }

            FirebaseApp app = FirebaseApp.initializeApp(builder.build());
            log.info("[Firebase] FirebaseApp initialized successfully (name={}, projectId={})",
                    app.getName(), app.getOptions().getProjectId());
        } catch (Exception e) {
            log.error("[Firebase] Failed to initialize FirebaseApp: {}. FCM push notifications are DISABLED.",
                    e.getMessage(), e);
        }
    }

    private InputStream resolveCredentialsStream() throws IOException {
        String envServiceAccount = System.getenv("FIREBASE_SERVICE_ACCOUNT");
        if (envServiceAccount != null && !envServiceAccount.isBlank()) {
            log.info("[Firebase] Loading credentials from FIREBASE_SERVICE_ACCOUNT env var");
            return toJsonStream(envServiceAccount);
        }

        String envJson = System.getenv("FIREBASE_CREDENTIALS_JSON");
        String json = (envJson != null && !envJson.isBlank()) ? envJson : credentialsJson;
        if (json != null && !json.isBlank()) {
            log.info("[Firebase] Loading credentials from FIREBASE_CREDENTIALS_JSON");
            return toJsonStream(json);
        }

        String googleAppCreds = System.getenv("GOOGLE_APPLICATION_CREDENTIALS");
        if (googleAppCreds != null && !googleAppCreds.isBlank()) {
            Path path = Path.of(googleAppCreds.trim());
            if (Files.isRegularFile(path)) {
                log.info("[Firebase] Loading credentials from GOOGLE_APPLICATION_CREDENTIALS ({})", path);
                return Files.newInputStream(path);
            }
        }

        for (String secretPath : new String[]{
                RENDER_SECRET_PATH,
                RENDER_SECRET_NO_EXT_PATH,
                RENDER_SECRET_ALT_PATH,
                "/app/serviceAccountKey.json",
                "/app/serviceAccountKey"
        }) {
            Path renderSecret = Path.of(secretPath);
            if (Files.isRegularFile(renderSecret)) {
                log.info("[Firebase] Loading credentials from Render secret file ({})", secretPath);
                return Files.newInputStream(renderSecret);
            }
        }

        if (firebaseKeyLocation != null && !firebaseKeyLocation.isBlank()) {
            Resource resource = resolveResource(firebaseKeyLocation.trim());
            if (resource.exists()) {
                log.info("[Firebase] Loading credentials from {}", firebaseKeyLocation);
                return resource.getInputStream();
            }
        }

        return null;
    }

    private InputStream toJsonStream(String raw) {
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{")) {
            try {
                byte[] decoded = Base64.getDecoder().decode(trimmed);
                return new ByteArrayInputStream(decoded);
            } catch (IllegalArgumentException ignored) {
                // Fall through and let GoogleCredentials report parse error if invalid
            }
        }
        return new ByteArrayInputStream(trimmed.getBytes(StandardCharsets.UTF_8));
    }

    private Resource resolveResource(String location) {
        if (location.startsWith("classpath:")) {
            return new ClassPathResource(location.substring("classpath:".length()));
        }
        if (location.startsWith("file:")) {
            return new FileSystemResource(location.substring("file:".length()));
        }
        return new FileSystemResource(location);
    }
}
