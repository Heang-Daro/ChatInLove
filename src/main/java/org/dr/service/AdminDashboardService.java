package org.dr.service;

import com.google.firebase.FirebaseApp;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Aggregates live metrics, paginated directory listings, and trend chart statistics
 * for the Admin & SOC Console (SRP).
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardService {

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

    @Transactional(readOnly = true)
    public Map<String, Object> getOverview(User principal) {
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

        Map<String, User> userMap = resolveCallAndLocationUsers(openPrivateCalls, openGroupCalls, activeLiveLocations);
        List<Map<String, Object>> activeCallRows = buildActiveCallRows(openPrivateCalls, openGroupCalls, userMap);
        List<Map<String, Object>> liveLocationRows = buildLiveLocationRows(activeLiveLocations, userMap);

        List<Map<String, Object>> conversationRows = conversationRepository
                .findAll(PageRequest.of(0, 15, Sort.by(Sort.Direction.DESC, "updatedAt")))
                .getContent()
                .stream()
                .map(this::toConversationSummary)
                .toList();

        List<Map<String, Object>> userRows = userRepository
                .findAll(PageRequest.of(0, 15, Sort.by(Sort.Direction.DESC, "createdAt")))
                .getContent()
                .stream()
                .map(u -> toUserSummary(u, onlineIds))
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
        return body;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getUsers(int page, int size, String search, String filter) {
        Set<String> onlineIds = presenceService.onlineUserIds();
        List<User> filtered = userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt")).stream()
                .filter(u -> matchesUserFilter(u, filter, search, onlineIds))
                .toList();

        return paginate(filtered, page, size, u -> toUserSummary(u, onlineIds));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getConversations(int page, int size, String search) {
        List<Conversation> filtered = conversationRepository.findAll(Sort.by(Sort.Direction.DESC, "updatedAt")).stream()
                .filter(c -> matchesConversationSearch(c, search))
                .toList();

        return paginate(filtered, page, size, this::toConversationSummary);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getChartStats() {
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

            long socEvents = securityEventRepository.countByCreatedAtAfter(dayStart)
                    - securityEventRepository.countByCreatedAtAfter(dayEnd);
            if (socEvents < 0) socEvents = 0;

            dailyTrends.add(mapOf(
                    "date", dateLabel,
                    "users", totalUsers,
                    "messages", totalMessages,
                    "socEvents", socEvents
            ));
        }

        return mapOf(
                "dailyTrends", dailyTrends,
                "totalUsers", totalUsers,
                "totalMessages", totalMessages,
                "totalConversations", totalConversations,
                "totalCalls", totalCalls
        );
    }

    private Map<String, User> resolveCallAndLocationUsers(
            List<CallSession> openPrivateCalls,
            List<GroupCallSession> openGroupCalls,
            List<LiveLocationSession> activeLiveLocations) {
        Set<String> lookupUserIds = new HashSet<>();
        openPrivateCalls.forEach(c -> {
            lookupUserIds.add(c.getCallerId());
            lookupUserIds.add(c.getReceiverId());
        });
        openGroupCalls.forEach(g -> lookupUserIds.add(g.getCallerId()));
        activeLiveLocations.forEach(l -> lookupUserIds.add(l.getUserId()));
        return lookupUserIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(lookupUserIds).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    private List<Map<String, Object>> buildActiveCallRows(
            List<CallSession> openPrivateCalls,
            List<GroupCallSession> openGroupCalls,
            Map<String, User> userMap) {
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
        return activeCallRows;
    }

    private List<Map<String, Object>> buildLiveLocationRows(
            List<LiveLocationSession> activeLiveLocations,
            Map<String, User> userMap) {
        return activeLiveLocations.stream()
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
    }

    private boolean matchesUserFilter(User u, String filter, String search, Set<String> onlineIds) {
        if ("ONLINE".equalsIgnoreCase(filter) && !onlineIds.contains(u.getId())) return false;
        if ("ADMIN".equalsIgnoreCase(filter) && u.getRole() != UserRole.ADMIN) return false;
        if ("FCM".equalsIgnoreCase(filter) && (u.getFcmToken() == null || u.getFcmToken().isBlank())) return false;
        if ("NO_FCM".equalsIgnoreCase(filter) && u.getFcmToken() != null && !u.getFcmToken().isBlank()) return false;
        if (search != null && !search.isBlank()) {
            String q = search.trim().toLowerCase();
            String name = u.getUsername() != null ? u.getUsername().toLowerCase() : "";
            String email = u.getEmail() != null ? u.getEmail().toLowerCase() : "";
            return name.contains(q) || email.contains(q);
        }
        return true;
    }

    private boolean matchesConversationSearch(Conversation c, String search) {
        if (search == null || search.isBlank()) return true;
        String q = search.trim().toLowerCase();
        String name = c.getName() != null ? c.getName().toLowerCase() : "";
        String type = c.getType() != null ? c.getType().name().toLowerCase() : "";
        return name.contains(q) || type.contains(q);
    }

    private Map<String, Object> toUserSummary(User u, Set<String> onlineIds) {
        return mapOf(
                "id", u.getId(),
                "username", u.getUsername(),
                "email", u.getEmail(),
                "role", u.getRole().name(),
                "hasFcmToken", u.getFcmToken() != null && !u.getFcmToken().isBlank(),
                "hasVoipToken", u.getVoipToken() != null && !u.getVoipToken().isBlank(),
                "online", onlineIds.contains(u.getId()),
                "createdAt", u.getCreatedAt()
        );
    }

    private Map<String, Object> toConversationSummary(Conversation c) {
        return mapOf(
                "id", c.getId(),
                "name", c.getName() != null ? c.getName() : "(Private Chat)",
                "type", c.getType().name(),
                "status", c.getStatus() != null ? c.getStatus().name() : "ACCEPTED",
                "backgroundTemplate", c.getBackgroundTemplate() != null ? c.getBackgroundTemplate() : "",
                "lastMessageAt", c.getLastMessageAt(),
                "updatedAt", c.getUpdatedAt()
        );
    }

    private <T> Map<String, Object> paginate(List<T> items, int page, int size, Function<T, Map<String, Object>> mapper) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int total = items.size();
        int start = Math.min(safePage * safeSize, total);
        int end = Math.min(start + safeSize, total);
        List<Map<String, Object>> content = items.subList(start, end).stream().map(mapper).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("number", safePage);
        result.put("size", safeSize);
        result.put("totalElements", (long) total);
        result.put("totalPages", (int) Math.ceil((double) total / safeSize));
        return result;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
