package org.dr.controller;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.dr.dto.response.UserPresenceResponse;
import org.dr.dto.response.UserResponse;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.dr.service.DeviceSessionService;
import org.dr.service.JwtService;
import org.dr.service.PresenceService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class PublicUserController {

    private final UserRepository repository;
    private final PresenceService presenceService;
    private final DeviceSessionService deviceSessionService;
    private final JwtService jwtService;

    @GetMapping({"/search", "/search/{username}"})
    public ResponseEntity<List<UserResponse>> findUserByUsername(
            @PathVariable(required = false) String username,
            @RequestParam(name = "username", required = false) String usernameQuery) {
        String searchTerm = username != null ? username : usernameQuery;
        if (searchTerm == null || searchTerm.isBlank()) return ResponseEntity.badRequest().build();
        List<User> users = repository.findByUsernameContainingIgnoreCase(searchTerm.trim());
        return ResponseEntity.ok(users.stream()
                .map(u -> UserResponse.builder()
                        .id(u.getId())
                        .email(u.getEmail())
                        .username(u.getUsername())
                        .profileImageUrl(u.getProfileImageUrl())
                        .foregroundImageUrl(u.getForegroundImageUrl())
                        .isBot(u.isBot())
                        .displayName(u.getDisplayName())
                        .isVerified(u.isVerified())
                        .build())
                .collect(Collectors.toList()));
    }

    /** GET /api/users/online — all currently-online users */
    @GetMapping("/online")
    public ResponseEntity<List<UserPresenceResponse>> getOnlineUsers() {
        Set<String> onlineIds = presenceService.onlineUserIds();
        if (onlineIds.isEmpty()) return ResponseEntity.ok(List.of());
        List<User> users = repository.findAllById(onlineIds);
        return ResponseEntity.ok(users.stream()
                .map(u -> new UserPresenceResponse(
                        u.getId(), u.getUsername(), u.getProfileImageUrl(), true, null))
                .collect(Collectors.toList()));
    }

    /** GET /api/users/{userId}/presence — single-user presence */
    @GetMapping("/{userId}/presence")
    public ResponseEntity<UserPresenceResponse> getUserPresence(@PathVariable String userId) {
        return repository.findById(userId).map(u -> {
            boolean online  = presenceService.isOnline(userId);
            Instant ls     = presenceService.getLastSeen(userId);
            Instant lastSeen = online ? null : ls;
            return ResponseEntity.ok(new UserPresenceResponse(
                    u.getId(), u.getUsername(), u.getProfileImageUrl(), online, lastSeen));
        }).orElse(ResponseEntity.notFound().build());
    }

    /** POST /api/users/fcm-token or /api/users/push-tokens — update current user's FCM/VoIP push tokens */
    @PostMapping({"/fcm-token", "/push-tokens"})
    public ResponseEntity<Void> updateFcmToken(
            @org.springframework.security.core.annotation.AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        if (principal == null) return ResponseEntity.status(401).build();
        if (body == null) return ResponseEntity.ok().build();

        String fcmToken = body.get("fcmToken");
        String voipToken = body.get("voipToken");
        String sessionId = extractSessionId(request);
        deviceSessionService.updatePushTokens(principal.getId(), sessionId, fcmToken, voipToken);
        return ResponseEntity.ok().build();
    }

    private String extractSessionId(HttpServletRequest request) {
        if (request == null) return null;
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
