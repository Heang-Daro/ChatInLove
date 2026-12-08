package org.dr.service.auth;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.exception.InvalidCredentialsException;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.dr.service.SocSecurityService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class GoogleAuthProviderBridge implements AuthProviderBridge {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RestTemplate restTemplate;
    private final SocSecurityService socSecurityService;

    @Value("${app.oauth2.google.client-id:}")
    private String googleClientIds;

    @Override
    public String providerName() {
        return "GOOGLE";
    }

    @Override
    @SuppressWarnings("unchecked")
    public AuthOutcome authenticate(AuthCommand command) {
        if (command.idToken() == null || command.idToken().isBlank()) {
            throw new InvalidCredentialsException("Google idToken is required");
        }

        Map<String, Object> tokenInfo;
        try {
            tokenInfo = restTemplate.getForObject(
                    "https://oauth2.googleapis.com/tokeninfo?id_token={idToken}",
                    Map.class,
                    command.idToken().trim()
            );
        } catch (RestClientException e) {
            log.warn("Google ID token verification failed: {}", e.getMessage());
            throw new InvalidCredentialsException("Invalid Google ID token");
        }

        if (tokenInfo == null || tokenInfo.get("email") == null || tokenInfo.get("sub") == null) {
            throw new InvalidCredentialsException("Invalid Google ID token payload");
        }

        String emailVerified = String.valueOf(tokenInfo.getOrDefault("email_verified", "false"));
        if (!"true".equalsIgnoreCase(emailVerified)) {
            throw new InvalidCredentialsException("Google email is not verified");
        }

        if (googleClientIds != null && !googleClientIds.isBlank()) {
            String aud = String.valueOf(tokenInfo.getOrDefault("aud", ""));
            boolean audMatch = Arrays.stream(googleClientIds.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .anyMatch(aud::equals);
            if (!audMatch) {
                log.warn("Google ID token audience mismatch: aud={}", aud);
                throw new InvalidCredentialsException("Google token audience mismatch");
            }
        }

        String sub = String.valueOf(tokenInfo.get("sub")).trim();
        String normalizedEmail = String.valueOf(tokenInfo.get("email")).trim().toLowerCase();
        String googleName = tokenInfo.get("name") != null ? String.valueOf(tokenInfo.get("name")).trim() : null;
        String picture = tokenInfo.get("picture") != null ? String.valueOf(tokenInfo.get("picture")).trim() : null;

        String requestedUsername = (command.username() != null && !command.username().isBlank())
                ? command.username().trim()
                : null;

        User user = userRepository.findByAuthProviderAndProviderId("GOOGLE", sub)
                .or(() -> userRepository.findByEmail(normalizedEmail))
                .orElse(null);

        boolean isNewUser = false;
        if (user == null) {
            isNewUser = true;
            String initialUsername = requestedUsername != null
                    ? requestedUsername
                    : (googleName != null && !googleName.isBlank()
                            ? googleName
                            : normalizedEmail.substring(0, normalizedEmail.indexOf('@')));

            user = User.builder()
                    .email(normalizedEmail)
                    .username(initialUsername)
                    .passwordHash(passwordEncoder.encode(UUID.randomUUID().toString()))
                    .profileImageUrl(picture)
                    .authProvider("GOOGLE")
                    .providerId(sub)
                    .build();
            user = userRepository.save(user);
            log.info("User registered via GOOGLE bridge: {} (username={})", user.getEmail(), user.getUsername());
        } else {
            boolean dirty = false;
            if (user.getProviderId() == null || user.getProviderId().isBlank()) {
                user.setAuthProvider("GOOGLE");
                user.setProviderId(sub);
                dirty = true;
            }
            if (requestedUsername != null && !requestedUsername.equals(user.getUsername())) {
                user.setUsername(requestedUsername);
                dirty = true;
            }
            if ((user.getProfileImageUrl() == null || user.getProfileImageUrl().isBlank())
                    && picture != null && !picture.isBlank()) {
                user.setProfileImageUrl(picture);
                dirty = true;
            }
            if (dirty) {
                user = userRepository.save(user);
            }
            log.info("User logged in via GOOGLE bridge: {} (username={})", user.getEmail(), user.getUsername());
        }

        user = socSecurityService.syncConfiguredAdminRole(user);
        if (socSecurityService.isAdminUser(user)) {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            HttpServletRequest req = attrs != null ? attrs.getRequest() : null;
            String ip = SocSecurityService.extractClientIp(req);
            String ua = req != null ? req.getHeader("User-Agent") : null;
            socSecurityService.recordSuccessfulAdminLogin(user, "GOOGLE", ip, ua);
        }

        return new AuthOutcome(user, isNewUser);
    }
}
