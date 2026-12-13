package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.request.ChangePasswordRequest;
import org.dr.dto.request.DeviceLocationRequest;
import org.dr.dto.request.GoogleAuthRequest;
import org.dr.dto.request.LoginRequest;
import org.dr.dto.request.RefreshTokenRequest;
import org.dr.dto.request.RegisterRequest;
import org.dr.dto.request.UpdateProfileRequest;
import org.dr.dto.request.UpdateUsernameRequest;
import org.dr.dto.response.AuthResponse;
import org.dr.dto.response.DeviceSessionResponse;
import org.dr.dto.response.SharedProfileResponse;
import org.dr.dto.response.UserResponse;
import org.dr.model.User;
import org.dr.service.AuthenticationService;
import org.dr.service.DeviceSessionService;
import org.dr.service.JwtService;
import org.dr.service.ProfileMediaService;
import org.dr.service.SharedProfileService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthenticationService authService;
    private final DeviceSessionService deviceSessionService;
    private final JwtService jwtService;
    private final ProfileMediaService profileMediaService;
    private final SharedProfileService sharedProfileService;

    @org.springframework.beans.factory.annotation.Value("${app.oauth2.google.client-id:}")
    private String googleClientIds;

    @GetMapping("/oauth-config")
    public ResponseEntity<java.util.Map<String, String>> getOAuthConfig() {
        String firstClientId = "";
        if (googleClientIds != null && !googleClientIds.isBlank()) {
            firstClientId = googleClientIds.split(",")[0].trim();
        }
        return ResponseEntity.ok(java.util.Map.of("googleClientId", firstClientId));
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    @PostMapping("/google")
    public ResponseEntity<AuthResponse> googleAuth(@Valid @RequestBody GoogleAuthRequest request) {
        return ResponseEntity.ok(authService.authenticateWithGoogle(request));
    }

    @RequestMapping(value = "/username", method = {RequestMethod.PUT, RequestMethod.PATCH})
    public ResponseEntity<UserResponse> updateUsername(@AuthenticationPrincipal User user,
            @Valid @RequestBody UpdateUsernameRequest request) {
        return ResponseEntity.ok(authService.updateUsername(user.getId(), request.username()));
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refreshToken(@Valid @RequestBody RefreshTokenRequest request) {
        return ResponseEntity.ok(authService.refreshToken(request));
    }

    @PutMapping("/profile")
    public ResponseEntity<UserResponse> updateProfile(@AuthenticationPrincipal User user,
            @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(authService.updateProfile(user.getId(), request));
    }

    @RequestMapping(value = "/language", method = {RequestMethod.PUT, RequestMethod.PATCH})
    public ResponseEntity<UserResponse> updatePreferredLanguage(@AuthenticationPrincipal User user,
            @Valid @RequestBody org.dr.dto.request.UpdateLanguageRequest request) {
        return ResponseEntity.ok(authService.updatePreferredLanguage(user.getId(), request.language()));
    }

    @PostMapping("/profile/share-token/regenerate")
    public ResponseEntity<SharedProfileResponse> regenerateShareToken(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(sharedProfileService.regenerateShareToken(user.getId()));
    }

    /** Upload or replace the authenticated user's optional profile avatar. Multipart field: file. */
    @PostMapping(value = "/profile/image", consumes = "multipart/form-data")
    public ResponseEntity<UserResponse> uploadProfileImage(@AuthenticationPrincipal User user,
            @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(profileMediaService.uploadProfileImage(user.getId(), file));
    }

    /** Upload or replace the authenticated user's optional profile foreground/banner. Multipart field: file. */
    @PostMapping(value = "/profile/foreground", consumes = "multipart/form-data")
    public ResponseEntity<UserResponse> uploadForegroundImage(@AuthenticationPrincipal User user,
            @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(profileMediaService.uploadForegroundImage(user.getId(), file));
    }

    @PutMapping("/change-password")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal User user,
            @Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(user.getId(), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal User user, HttpServletRequest request) {
        String sessionId = extractSessionId(request);
        if (sessionId == null) return ResponseEntity.noContent().build();
        authService.logout(user.getId(), sessionId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(@AuthenticationPrincipal User user) {
        authService.logoutAll(user.getId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/principal")
    public ResponseEntity<UserResponse> getPrincipal(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(toUserResponse(user));
    }

    @GetMapping("/devices")
    public ResponseEntity<List<DeviceSessionResponse>> getDevices(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(deviceSessionService.getUserDevices(user.getId()));
    }

    @GetMapping("/devices/current")
    public ResponseEntity<DeviceSessionResponse> getCurrentDevice(@AuthenticationPrincipal User user,
            HttpServletRequest request) {
        String sessionId = extractSessionId(request);
        if (sessionId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(deviceSessionService.getCurrentDevice(user.getId(), sessionId));
    }

    @DeleteMapping("/devices/{id}")
    public ResponseEntity<Void> revokeDevice(@AuthenticationPrincipal User user,
            HttpServletRequest request,
            @PathVariable String id) {
        String callerSessionId = extractSessionId(request);
        deviceSessionService.revokeDeviceSession(user.getId(), id, callerSessionId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/devices/location")
    public ResponseEntity<Void> updateDeviceLocation(@AuthenticationPrincipal User user,
            HttpServletRequest request,
            @Valid @RequestBody(required = false) DeviceLocationRequest location) {
        String sessionId = extractSessionId(request);
        if (sessionId == null) return ResponseEntity.noContent().build();
        deviceSessionService.updateLocation(user.getId(), sessionId, location, request);
        return ResponseEntity.noContent().build();
    }

    @RequestMapping(value = "/devices/current/push-tokens", method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Void> updateCurrentDevicePushTokens(
            @AuthenticationPrincipal User user,
            HttpServletRequest request,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (body == null) return ResponseEntity.ok().build();

        String sessionId = extractSessionId(request);
        String fcmToken = body.get("fcmToken");
        String voipToken = body.get("voipToken");
        deviceSessionService.updatePushTokens(user.getId(), sessionId, fcmToken, voipToken);
        return ResponseEntity.ok().build();
    }

    private UserResponse toUserResponse(User user) {
        String effectiveShareToken = (user.getShareToken() != null && !user.getShareToken().isBlank())
                ? user.getShareToken()
                : user.getUsername();
        return new UserResponse(user.getId(), user.getEmail(), user.getUsername(),
                user.getProfileImageUrl(), user.getForegroundImageUrl(),
                user.isBot(), effectiveShareToken, user.getDisplayName(), user.getBio());
    }

    private String extractSessionId(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7).trim();
        if (token.isEmpty() || !jwtService.isTokenValid(token)) return null;
        try {
            return jwtService.extractSessionId(token);
        } catch (Exception e) {
            return null;
        }
    }
}
