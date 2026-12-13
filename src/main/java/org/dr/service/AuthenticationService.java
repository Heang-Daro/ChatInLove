package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.bot.AuthActivityAlertEvent;
import org.dr.dto.request.DeviceLocationRequest;
import org.dr.dto.request.GoogleAuthRequest;
import org.dr.dto.request.LoginRequest;
import org.dr.dto.request.RefreshTokenRequest;
import org.dr.dto.request.RegisterRequest;
import org.dr.dto.request.UpdateProfileRequest;
import org.dr.dto.response.AuthResponse;
import org.dr.dto.response.UserResponse;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.InvalidCredentialsException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.DeviceSession;
import org.dr.model.User;
import org.dr.model.enums.DeviceType;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.auth.AuthCommand;
import org.dr.service.auth.AuthOutcome;
import org.dr.service.auth.AuthProviderBridge;
import org.dr.util.EmailValidation;
import org.dr.util.TokenGenerator;
import org.dr.ws.WebSocketSessionRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.socket.CloseStatus;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthenticationService {

    private final UserRepository userRepository;
    private final DeviceSessionRepository deviceSessionRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final DeviceLocationResolver locationResolver;
    private final List<AuthProviderBridge> providerBridges;
    private final ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private WebSocketSessionRegistry webSocketSessionRegistry;

    private Map<String, AuthProviderBridge> bridgeMap;

    private AuthProviderBridge resolveBridge(String provider) {
        if (bridgeMap == null) {
            bridgeMap = providerBridges.stream()
                    .collect(Collectors.toMap(b -> b.providerName().toUpperCase(), Function.identity()));
        }
        AuthProviderBridge bridge = bridgeMap.get(provider);
        if (bridge == null) {
            throw new IllegalArgumentException("Unsupported auth provider: " + provider);
        }
        return bridge;
    }

    // -------------------------------------------------------------------------
    // Auth (Bridge abstraction)
    // -------------------------------------------------------------------------

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        return authenticate(new AuthCommand(
                request.provider(),
                true,
                request.email(),
                request.password(),
                request.username(),
                request.idToken(),
                request.location()
        ));
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        return authenticate(new AuthCommand(
                request.provider(),
                false,
                request.email(),
                request.password(),
                request.username(),
                request.idToken(),
                request.location()
        ));
    }

    @Transactional
    public AuthResponse authenticateWithGoogle(GoogleAuthRequest request) {
        return authenticate(new AuthCommand(
                "GOOGLE",
                false,
                null,
                null,
                request.username(),
                request.idToken(),
                request.location()
        ));
    }

    @Transactional
    public AuthResponse authenticate(AuthCommand command) {
        AuthProviderBridge bridge = resolveBridge(command.resolvedProvider());
        AuthOutcome outcome = bridge.authenticate(command);
        return createDeviceSessionAndReturnAuth(outcome.user(), command.location(), outcome.isNewUser());
    }

    @Transactional
    public UserResponse updateUsername(String userId, String username) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        user.setUsername(username.trim());
        return toUserResponse(userRepository.save(user));
    }

    @Transactional
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        if (!jwtService.isTokenValid(request.refreshToken()) || !jwtService.isRefreshToken(request.refreshToken())) {
            throw new InvalidCredentialsException("Invalid or expired refresh token");
        }
        String userId = jwtService.extractUserId(request.refreshToken());
        String sessionId = jwtService.extractSessionId(request.refreshToken());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        DeviceSession session = deviceSessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Session not found"));
        if (session.isRevoked() || session.getExpiresAt().isBefore(Instant.now())) {
            throw new InvalidCredentialsException("Session expired or revoked");
        }
        session.setLastActiveAt(Instant.now());
        deviceSessionRepository.save(session);
        String accessToken = jwtService.generateAccessToken(user.getId(), sessionId);
        return AuthResponse.builder()
                .userId(user.getId())
                .accessToken(accessToken)
                .tokenType("Bearer")
                .expiresIn((long) jwtService.getExpirationTimeInSeconds(accessToken))
                .build();
    }

    // -------------------------------------------------------------------------
    // Profile
    // -------------------------------------------------------------------------

    @Transactional
    public UserResponse updateProfile(String userId, UpdateProfileRequest request) {
        String normalizedEmail = EmailValidation.normalizeAndRequireValid(request.email());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (userRepository.existsByEmailAndIdNot(normalizedEmail, userId)) {
            throw new DuplicateResourceException("Email already registered: " + normalizedEmail);
        }
        org.dr.service.security.ReservedIdentityValidator.assertNotReserved(request.username(), "username");
        org.dr.service.security.ReservedIdentityValidator.assertNotReserved(request.displayName(), "display name");
        user.setEmail(normalizedEmail);
        user.setUsername(request.username().trim());
        if (request.displayName() != null) {
            user.setDisplayName(request.displayName().isBlank() ? null : request.displayName().trim());
        }
        if (request.bio() != null) {
            user.setBio(request.bio().isBlank() ? null : request.bio().trim());
        }
        if (request.preferredLanguage() != null && !request.preferredLanguage().isBlank()) {
            user.setPreferredLanguage(org.dr.service.notification.SupportedLanguage
                    .requireSupportedCode(request.preferredLanguage()));
        }
        return toUserResponse(userRepository.save(user));
    }

    @Transactional
    public UserResponse updatePreferredLanguage(String userId, String language) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        user.setPreferredLanguage(org.dr.service.notification.SupportedLanguage.requireSupportedCode(language));
        return toUserResponse(userRepository.save(user));
    }

    @Transactional(readOnly = true)
    public UserResponse getUserResponse(String userId) {
        return toUserResponse(userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found")));
    }

    private UserResponse toUserResponse(User user) {
        String effectiveShareToken = (user.getShareToken() != null && !user.getShareToken().isBlank())
                ? user.getShareToken()
                : user.getUsername();
        String effectivePlan = (user.getPlanTier() == org.dr.model.enums.PlanTier.PREMIUM
                && (user.getPlanExpiresAt() == null || user.getPlanExpiresAt().isAfter(Instant.now())))
                ? org.dr.model.enums.PlanTier.PREMIUM.name()
                : org.dr.model.enums.PlanTier.FREE.name();
        return new UserResponse(user.getId(), user.getEmail(), user.getUsername(),
                user.getProfileImageUrl(), user.getForegroundImageUrl(),
                user.isBot(), effectiveShareToken, user.getDisplayName(), user.getBio(),
                user.getPreferredLanguage(), effectivePlan, user.getPlanExpiresAt(),
                user.isVerified());
    }

    // -------------------------------------------------------------------------
    // Password
    // -------------------------------------------------------------------------

    @Transactional
    public void changePassword(String userId, String currentPassword, String newPassword) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new InvalidCredentialsException("Current password is incorrect");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new InvalidCredentialsException("New password must be different from the current password");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        log.info("Password changed for user {}", userId);
    }

    // -------------------------------------------------------------------------
    // Sessions
    // -------------------------------------------------------------------------

    @Transactional
    public void logout(String userId, String sessionId) {
        DeviceSession session = deviceSessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Session not found"));
        session.setRevoked(true);
        deviceSessionRepository.save(session);
        closeWebSocketAfterCommit(() -> {
            if (webSocketSessionRegistry != null) {
                webSocketSessionRegistry.closeByDeviceSessionId(sessionId, CloseStatus.POLICY_VIOLATION);
            }
        });
        log.info("User {} logged out from session {}", userId, sessionId);
    }

    @Transactional
    public void logoutAll(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        var sessions = deviceSessionRepository.findByUserAndRevokedFalse(user);
        sessions.forEach(s -> s.setRevoked(true));
        deviceSessionRepository.saveAll(sessions);
        closeWebSocketAfterCommit(() -> {
            if (webSocketSessionRegistry != null) {
                webSocketSessionRegistry.closeAllForUser(userId, CloseStatus.POLICY_VIOLATION);
            }
        });
        log.info("User {} logged out from all devices", userId);
    }

    private void closeWebSocketAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    @Transactional
    private AuthResponse createDeviceSessionAndReturnAuth(User user, DeviceLocationRequest bodyLocation, boolean isNewUser) {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        HttpServletRequest request = attributes == null ? null : attributes.getRequest();

        if (isNewUser && user.getPreferredLanguage() == null && request != null) {
            org.dr.service.notification.SupportedLanguage.parseTag(request.getHeader("Accept-Language"))
                    .ifPresent(lang -> {
                        user.setPreferredLanguage(lang.code());
                        userRepository.save(user);
                    });
        }

        String ipAddress = request != null ? getClientIpAddress(request) : "0.0.0.0";
        String userAgent = (request != null && request.getHeader("User-Agent") != null)
                ? request.getHeader("User-Agent") : "Unknown";

        DeviceLocationRequest location = locationResolver.resolve(bodyLocation, request);

        DeviceSession session = DeviceSession.builder()
                .user(user)
                .deviceName(locationResolver.resolveDeviceName(request, getDeviceName(userAgent)))
                .deviceType(resolveDeviceType(request, userAgent))
                .ipAddress(ipAddress)
                .userAgent(userAgent)
                .lastActiveAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(7 * 24 * 60 * 60L))
                .refreshTokenHash(hashToken(TokenGenerator.generateSecureToken()))
                .build();
        session = deviceSessionRepository.save(session);

        if (location != null) {
            applyLocation(session, location);
            session = deviceSessionRepository.save(session);
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(AuthActivityAlertEvent.builder()
                    .eventType(isNewUser
                            ? AuthActivityAlertEvent.EventType.REGISTER
                            : AuthActivityAlertEvent.EventType.LOGIN)
                    .userId(user.getId())
                    .username(user.getUsername())
                    .email(user.getEmail())
                    .provider(user.getAuthProvider())
                    .ipAddress(session.getIpAddress())
                    .deviceName(session.getDeviceName())
                    .deviceType(session.getDeviceType() != null ? session.getDeviceType().name() : null)
                    .deviceSessionId(session.getId())
                    .city(session.getCity())
                    .country(session.getCountry())
                    .occurredAt(Instant.now())
                    .build());
        }

        String accessToken = jwtService.generateAccessToken(user.getId(), session.getId());
        String refreshToken = jwtService.generateRefreshToken(user.getId(), session.getId());

        return AuthResponse.builder()
                .userId(user.getId())
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn((long) jwtService.getExpirationTimeInSeconds(accessToken))
                .username(user.getUsername())
                .isNewUser(isNewUser)
                .build();
    }

    private DeviceType resolveDeviceType(HttpServletRequest request, String userAgent) {
        DeviceType fromHeader = locationResolver.resolveDeviceType(request);
        if (fromHeader != null) return fromHeader;
        if (userAgent != null) {
            String ua = userAgent.toLowerCase();
            if (ua.contains("android")) return DeviceType.ANDROID;
            if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ios")) return DeviceType.IOS;
            if (ua.contains("windows") || ua.contains("macintosh") || ua.contains("x11")) return DeviceType.DESKTOP;
        }
        return DeviceType.WEB;
    }

    private void applyLocation(DeviceSession session, DeviceLocationRequest location) {
        if (location.mapX() != null) session.setMapX(location.mapX());
        if (location.mapY() != null) session.setMapY(location.mapY());
        if (location.city() != null && !location.city().isBlank()) session.setCity(location.city());
        if (location.country() != null && !location.country().isBlank()) session.setCountry(location.country());
        session.setLocationUpdatedAt(Instant.now());
    }

    private String getClientIpAddress(HttpServletRequest request) {
        for (String header : new String[]{"X-Forwarded-For", "CF-Connecting-IP", "X-Forwarded-Host", "X-Real-IP"}) {
            String ip = request.getHeader(header);
            if (ip != null && !ip.isEmpty() && !"unknown".equalsIgnoreCase(ip)) return ip.split(",")[0];
        }
        return request.getRemoteAddr();
    }

    private String getDeviceName(String userAgent) {
        if (userAgent == null) return "Unknown Device";
        if (userAgent.contains("Chrome")) return "Chrome";
        if (userAgent.contains("Firefox")) return "Firefox";
        if (userAgent.contains("Safari")) return "Safari";
        if (userAgent.contains("Edge")) return "Edge";
        if (userAgent.contains("Mobile")) return "Mobile";
        return "Web Browser";
    }

    private String hashToken(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                String v = Integer.toHexString(0xff & b);
                if (v.length() == 1) hex.append('0');
                hex.append(v);
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Error hashing token", e);
        }
    }
}
