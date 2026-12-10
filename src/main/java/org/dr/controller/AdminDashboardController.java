package org.dr.controller;

import com.google.firebase.FirebaseApp;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.dr.model.CallSession;
import org.dr.model.Conversation;
import org.dr.model.GroupCallSession;
import org.dr.model.LiveLocationSession;
import org.dr.model.User;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.LiveLocationStatus;
import org.dr.model.enums.UserRole;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.LiveLocationSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.SecurityEventRepository;
import org.dr.repository.UserRepository;
import org.dr.service.PresenceService;
import org.dr.service.SocSecurityService;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/dashboard")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminDashboardController {

    private static final List<CallSessionStatus> OPEN_CALL_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final CallSessionRepository callSessionRepository;
    private final GroupCallSessionRepository groupCallSessionRepository;
    private final LiveLocationSessionRepository liveLocationSessionRepository;
    private final SecurityEventRepository securityEventRepository;
    private final PresenceService presenceService;
    private final SocSecurityService socSecurityService;

    @GetMapping("/overview")
    @Transactional(readOnly = true)
    public ResponseEntity<Map<String, Object>> getOverview(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf(
                    "status", "403",
                    "error", "FORBIDDEN",
                    "message", "Admin role required. Set ADMIN_EMAILS in environment variables to grant access."
            ));
        }

        Instant now = Instant.now();
        Set<String> onlineIds = presenceService.onlineUserIds();
        List<User> onlineUsers = onlineIds.isEmpty() ? List.of() : userRepository.findAllById(onlineIds);

        List<CallSession> openPrivateCalls = callSessionRepository.findByStatuses(OPEN_CALL_STATUSES);
        List<GroupCallSession> openGroupCalls = groupCallSessionRepository.findAll().stream()
                .filter(g -> g.getStatus() == CallSessionStatus.RINGING || g.getStatus() == CallSessionStatus.ACTIVE)
                .toList();

        List<LiveLocationSession> activeLiveLocations = liveLocationSessionRepository
                .findByStatusAndExpiresAtLessThanEqual(LiveLocationStatus.ACTIVE, now.plusSeconds(365L * 24 * 3600))
                .stream()
                .filter(s -> s.getExpiresAt().isAfter(now))
                .toList();

        Set<String> lookupUserIds = new HashSet<>();
        openPrivateCalls.forEach(c -> {
            lookupUserIds.add(c.getCallerId());
            lookupUserIds.add(c.getReceiverId());
        });
        openGroupCalls.forEach(g -> lookupUserIds.add(g.getCallerId()));
        activeLiveLocations.forEach(l -> lookupUserIds.add(l.getUserId()));
        Map<String, User> userMap = lookupUserIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(lookupUserIds).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity()));

        List<Map<String, Object>> activeCallRows = new ArrayList<>();
        for (CallSession c : openPrivateCalls) {
            User caller = userMap.get(c.getCallerId());
            User receiver = userMap.get(c.getReceiverId());
            activeCallRows.add(mapOf(
                    "id", c.getId(),
                    "kind", "PRIVATE",
                    "callType", c.getCallType().name(),
                    "status", c.getStatus().name(),
                    "caller", caller != null ? caller.getUsername() : c.getCallerId(),
                    "target", receiver != null ? receiver.getUsername() : c.getReceiverId(),
                    "createdAt", c.getCreatedAt()
            ));
        }
        for (GroupCallSession g : openGroupCalls) {
            User caller = userMap.get(g.getCallerId());
            activeCallRows.add(mapOf(
                    "id", g.getId(),
                    "kind", "GROUP",
                    "callType", g.getCallType().name(),
                    "status", g.getStatus().name(),
                    "caller", caller != null ? caller.getUsername() : g.getCallerId(),
                    "target", "Conv: " + g.getConversationId() + " (" + g.getActiveParticipantIds().size() + " in call)",
                    "createdAt", g.getCreatedAt()
            ));
        }

        List<Map<String, Object>> liveLocationRows = activeLiveLocations.stream()
                .map(s -> {
                    User u = userMap.get(s.getUserId());
                    return mapOf(
                            "sessionId", s.getId(),
                            "conversationId", s.getConversationId(),
                            "userId", s.getUserId(),
                            "username", u != null ? u.getUsername() : s.getUserId(),
                            "latitude", s.getLatitude(),
                            "longitude", s.getLongitude(),
                            "label", s.getLabel() != null ? s.getLabel() : "",
                            "expiresAt", s.getExpiresAt(),
                            "lastUpdatedAt", s.getLastUpdatedAt()
                    );
                })
                .toList();

        List<Conversation> recentConversations = conversationRepository
                .findAll(PageRequest.of(0, 15, Sort.by(Sort.Direction.DESC, "updatedAt")))
                .getContent();
        List<Map<String, Object>> conversationRows = recentConversations.stream()
                .map(c -> mapOf(
                        "id", c.getId(),
                        "name", c.getName() != null ? c.getName() : "(Private Chat)",
                        "type", c.getType().name(),
                        "status", c.getStatus() != null ? c.getStatus().name() : "ACCEPTED",
                        "backgroundTemplate", c.getBackgroundTemplate() != null ? c.getBackgroundTemplate() : "",
                        "lastMessageAt", c.getLastMessageAt(),
                        "updatedAt", c.getUpdatedAt()
                ))
                .toList();

        List<User> recentUsers = userRepository
                .findAll(PageRequest.of(0, 15, Sort.by(Sort.Direction.DESC, "createdAt")))
                .getContent();
        List<Map<String, Object>> userRows = recentUsers.stream()
                .map(u -> mapOf(
                        "id", u.getId(),
                        "username", u.getUsername(),
                        "email", u.getEmail(),
                        "role", u.getRole().name(),
                        "hasFcmToken", u.getFcmToken() != null && !u.getFcmToken().isBlank(),
                        "hasVoipToken", u.getVoipToken() != null && !u.getVoipToken().isBlank(),
                        "online", onlineIds.contains(u.getId()),
                        "createdAt", u.getCreatedAt()
                ))
                .toList();

        List<Map<String, Object>> onlineUserRows = onlineUsers.stream()
                .map(u -> mapOf(
                        "id", u.getId(),
                        "username", u.getUsername(),
                        "email", u.getEmail(),
                        "profileImageUrl", u.getProfileImageUrl() != null ? u.getProfileImageUrl() : ""
                ))
                .toList();

        Map<String, Object> stats = mapOf(
                "totalUsers", userRepository.count(),
                "onlineUsers", onlineIds.size(),
                "totalConversations", conversationRepository.count(),
                "totalMessages", messageRepository.count(),
                "activePrivateCalls", openPrivateCalls.size(),
                "activeGroupCalls", openGroupCalls.size(),
                "activeLiveLocations", activeLiveLocations.size()
        );

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serverTime", now);
        body.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L);
        body.put("firebaseInitialized", !FirebaseApp.getApps().isEmpty());
        body.put("currentUser", mapOf(
                "id", principal.getId(),
                "username", principal.getUsername(),
                "email", principal.getEmail(),
                "role", principal.getRole().name()
        ));
        body.put("stats", stats);
        body.put("onlineUsers", onlineUserRows);
        body.put("activeCalls", activeCallRows);
        body.put("activeLiveLocations", liveLocationRows);
        body.put("recentConversations", conversationRows);
        body.put("recentUsers", userRows);
        body.put("soc", socSecurityService.getSocSummary());

        return ResponseEntity.ok(body);
    }

    @GetMapping("/users")
    @Transactional(readOnly = true)
    public ResponseEntity<Object> getUsers(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String filter) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) return forbidden();

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Set<String> onlineIds = presenceService.onlineUserIds();

        List<User> allUsers = userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"));
        List<User> filtered = allUsers.stream().filter(u -> {
            if ("ONLINE".equalsIgnoreCase(filter) && !onlineIds.contains(u.getId())) return false;
            if ("ADMIN".equalsIgnoreCase(filter) && u.getRole() != UserRole.ADMIN) return false;
            if ("FCM".equalsIgnoreCase(filter) && (u.getFcmToken() == null || u.getFcmToken().isBlank())) return false;
            if ("NO_FCM".equalsIgnoreCase(filter) && u.getFcmToken() != null && !u.getFcmToken().isBlank()) return false;
            if (search != null && !search.isBlank()) {
                String q = search.trim().toLowerCase();
                String name = u.getUsername() != null ? u.getUsername().toLowerCase() : "";
                String email = u.getEmail() != null ? u.getEmail().toLowerCase() : "";
                if (!name.contains(q) && !email.contains(q)) return false;
            }
            return true;
        }).toList();

        int total = filtered.size();
        int start = Math.min(safePage * safeSize, total);
        int end = Math.min(start + safeSize, total);
        List<User> pageList = filtered.subList(start, end);

        List<Map<String, Object>> content = pageList.stream().map(u -> mapOf(
                "id", u.getId(),
                "username", u.getUsername(),
                "email", u.getEmail(),
                "role", u.getRole().name(),
                "hasFcmToken", u.getFcmToken() != null && !u.getFcmToken().isBlank(),
                "hasVoipToken", u.getVoipToken() != null && !u.getVoipToken().isBlank(),
                "online", onlineIds.contains(u.getId()),
                "createdAt", u.getCreatedAt()
        )).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("number", safePage);
        result.put("size", safeSize);
        result.put("totalElements", (long) total);
        result.put("totalPages", (int) Math.ceil((double) total / safeSize));
        return ResponseEntity.ok(result);
    }

    @GetMapping("/conversations")
    @Transactional(readOnly = true)
    public ResponseEntity<Object> getConversations(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) return forbidden();

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);

        List<Conversation> all = conversationRepository.findAll(Sort.by(Sort.Direction.DESC, "updatedAt"));
        List<Conversation> filtered = all.stream().filter(c -> {
            if (search != null && !search.isBlank()) {
                String q = search.trim().toLowerCase();
                String name = c.getName() != null ? c.getName().toLowerCase() : "";
                String type = c.getType() != null ? c.getType().name().toLowerCase() : "";
                if (!name.contains(q) && !type.contains(q)) return false;
            }
            return true;
        }).toList();

        int total = filtered.size();
        int start = Math.min(safePage * safeSize, total);
        int end = Math.min(start + safeSize, total);
        List<Conversation> pageList = filtered.subList(start, end);

        List<Map<String, Object>> content = pageList.stream().map(c -> mapOf(
                "id", c.getId(),
                "name", c.getName() != null ? c.getName() : "(Private Chat)",
                "type", c.getType().name(),
                "status", c.getStatus() != null ? c.getStatus().name() : "ACCEPTED",
                "backgroundTemplate", c.getBackgroundTemplate() != null ? c.getBackgroundTemplate() : "",
                "lastMessageAt", c.getLastMessageAt(),
                "updatedAt", c.getUpdatedAt()
        )).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("number", safePage);
        result.put("size", safeSize);
        result.put("totalElements", (long) total);
        result.put("totalPages", (int) Math.ceil((double) total / safeSize));
        return ResponseEntity.ok(result);
    }

    @GetMapping("/charts")
    @Transactional(readOnly = true)
    public ResponseEntity<Object> getChartStats(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        if (principal == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!socSecurityService.verifyAdminAccess(principal, request)) return forbidden();

        Instant now = Instant.now();
        List<Map<String, Object>> dailyTrends = new ArrayList<>();
        long totalUsers = userRepository.count();
        long totalMessages = messageRepository.count();
        long totalConversations = conversationRepository.count();
        long totalCalls = callSessionRepository.count();

        for (int i = 6; i >= 0; i--) {
            Instant dayStart = now.minus(Duration.ofDays(i)).truncatedTo(ChronoUnit.DAYS);
            Instant dayEnd = dayStart.plus(Duration.ofDays(1));

            String dateLabel = dayStart.atZone(ZoneId.systemDefault()).getMonthValue() + "/" +
                               dayStart.atZone(ZoneId.systemDefault()).getDayOfMonth();

            long socEvents = securityEventRepository.countByCreatedAtAfter(dayStart) - securityEventRepository.countByCreatedAtAfter(dayEnd);
            if (socEvents < 0) socEvents = 0;

            dailyTrends.add(mapOf(
                    "date", dateLabel,
                    "users", totalUsers,
                    "messages", totalMessages,
                    "socEvents", socEvents
            ));
        }

        return ResponseEntity.ok(mapOf(
                "dailyTrends", dailyTrends,
                "totalUsers", totalUsers,
                "totalMessages", totalMessages,
                "totalConversations", totalConversations,
                "totalCalls", totalCalls
        ));
    }

    private ResponseEntity<Object> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf(
                "status", "403",
                "error", "FORBIDDEN",
                "message", "Admin role required"
        ));
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
