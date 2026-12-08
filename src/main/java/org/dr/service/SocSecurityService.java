package org.dr.service;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.bot.SocAlertEvent;
import org.dr.model.BlockedIp;
import org.dr.model.SecurityEvent;
import org.dr.model.User;
import org.dr.model.enums.SecuritySeverity;
import org.dr.model.enums.UserRole;
import org.dr.repository.BlockedIpRepository;
import org.dr.repository.SecurityEventRepository;
import org.dr.repository.UserRepository;
import org.dr.util.EmailValidation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Security Operations Center (SOC) engine:
 * - In-memory sliding-window rate limiting + persisted IP blocklist
 * - Automatic IP banning on registration floods, disposable email spam, and brute-force attacks
 * - Per-account brute-force lockout
 * - Persistent security event audit trail
 * - Admin authorization with optional ADMIN_EMAILS bootstrap
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SocSecurityService {

    private static final Instant PERMANENT_BAN = Instant.ofEpochSecond(4102444800L); // year 2100
    public static final int LOGIN_LOCKOUT_MAX_ATTEMPTS = 5;
    public static final long LOGIN_LOCKOUT_DURATION_MS = 15 * 60_000L; // 15 minutes

    private static final Set<String> DEFAULT_BLOCKED_EMAIL_DOMAINS = Set.of(
            "example.com", "example.org", "example.net", "test.com", "invalid", "localhost",
            "mailinator.com", "guerrillamail.com", "guerrillamail.info", "tempmail.com",
            "temp-mail.org", "10minutemail.com", "yopmail.com", "throwaway.email",
            "trashmail.com", "sharklasers.com", "dispostable.com", "getnada.com",
            "fakeinbox.com", "maildrop.cc", "mintemail.com", "mohmal.com"
    );

    private final SecurityEventRepository securityEventRepository;
    private final BlockedIpRepository blockedIpRepository;
    private final UserRepository userRepository;
    private final PlatformTransactionManager transactionManager;
    private final ApplicationEventPublisher eventPublisher;

    private TransactionTemplate requiresNewTx() {
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tt;
    }

    @Value("${app.security.block-disposable-emails:true}")
    private boolean blockDisposableEmails;

    @Value("${app.security.admin-emails:}")
    private String adminEmailsConfig;

    @Value("${app.security.blocked-email-domains:}")
    private String extraBlockedEmailDomains;

    @Value("${app.security.whitelist-ips:}")
    private String whitelistIpsConfig;

    // ip -> expiresAt (PERMANENT_BAN means no expiry)
    private final Map<String, Instant> blockedIpCache = new ConcurrentHashMap<>();
    // key -> timestamps (epoch millis)
    private final Map<String, Deque<Long>> rateWindows = new ConcurrentHashMap<>();
    // ip -> violation timestamps (epoch millis)
    private final Map<String, Deque<Long>> violationWindows = new ConcurrentHashMap<>();
    // email -> failed login timestamps (epoch millis)
    private final Map<String, Deque<Long>> failedLoginByEmail = new ConcurrentHashMap<>();
    // email -> explicit lockout expiry timestamp (epoch millis)
    private final Map<String, Long> lockedAccountsUntil = new ConcurrentHashMap<>();
    // ip -> failed login timestamps (epoch millis)
    private final Map<String, Deque<Long>> failedLoginByIp = new ConcurrentHashMap<>();
    // ip -> distinct emails failed (credential stuffing detection)
    private final Map<String, Set<String>> failedEmailsByIp = new ConcurrentHashMap<>();

    @PostConstruct
    void initBlocklistCache() {
        try {
            Instant now = Instant.now();
            List<BlockedIp> active = blockedIpRepository.findByActiveTrueOrderByBlockedAtDesc();
            for (BlockedIp b : active) {
                if (b.isCurrentlyBlocked(now)) {
                    blockedIpCache.put(b.getIpAddress(), b.getExpiresAt() != null ? b.getExpiresAt() : PERMANENT_BAN);
                }
            }
            log.info("[SOC] Loaded {} active blocked IP(s) into memory cache", blockedIpCache.size());
        } catch (Exception e) {
            log.warn("[SOC] Could not preload blocked IPs cache: {}", e.getMessage());
        }
    }

    // ── Client IP extraction ───────────────────────────────────────────────────

    public static String extractClientIp(HttpServletRequest request) {
        if (request == null) return "unknown";
        for (String header : new String[]{"CF-Connecting-IP", "X-Forwarded-For", "X-Real-IP"}) {
            String value = request.getHeader(header);
            if (value != null && !value.isBlank() && !"unknown".equalsIgnoreCase(value)) {
                return value.split(",")[0].trim();
            }
        }
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }

    // ── IP Blocklist ───────────────────────────────────────────────────────────

    public boolean isIpWhitelisted(String ip) {
        if (ip == null || ip.isBlank() || whitelistIpsConfig == null || whitelistIpsConfig.isBlank()) return false;
        String trimmed = ip.trim();
        return Arrays.stream(whitelistIpsConfig.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .anyMatch(trimmed::equals);
    }

    public boolean isIpBlocked(String ip) {
        if (ip == null || ip.isBlank() || "unknown".equals(ip) || isIpWhitelisted(ip)) return false;
        Instant expiresAt = blockedIpCache.get(ip);
        if (expiresAt == null) return false;
        if (expiresAt.isBefore(Instant.now())) {
            blockedIpCache.remove(ip);
            return false;
        }
        return true;
    }

    public BlockedIp banIp(String ipAddress, String reason, String blockedBy, Integer durationHours) {
        String ip = ipAddress.trim();
        if ("SOC_AUTO".equals(blockedBy) && isIpWhitelisted(ip)) {
            log.info("[SOC] Skipping auto-ban for whitelisted IP {}", ip);
            return null;
        }
        Instant now = Instant.now();
        Instant expiresAt = (durationHours != null && durationHours > 0)
                ? now.plus(durationHours, ChronoUnit.HOURS)
                : null;

        // Populate in-memory cache immediately BEFORE DB write to drop concurrent flood threads instantly
        Instant prev = blockedIpCache.put(ip, expiresAt != null ? expiresAt : PERMANENT_BAN);
        if ("SOC_AUTO".equals(blockedBy) && prev != null && prev.isAfter(now)) {
            // Already banned in memory by another concurrent thread; skip duplicate DB write/log spam
            return blockedIpRepository.findByIpAddress(ip).orElse(null);
        }

        BlockedIp entity = requiresNewTx().execute(status -> {
            BlockedIp b = blockedIpRepository.findByIpAddress(ip).orElseGet(() ->
                    BlockedIp.builder().ipAddress(ip).build());
            b.setReason(reason != null && !reason.isBlank() ? reason.trim() : "Blocked by SOC");
            b.setBlockedBy(blockedBy != null ? blockedBy : "SOC_AUTO");
            b.setBlockedAt(now);
            b.setExpiresAt(expiresAt);
            b.setActive(true);
            b = blockedIpRepository.save(b);

            String eventType = "SOC_AUTO".equals(b.getBlockedBy()) ? "IP_AUTO_BANNED" : "IP_MANUALLY_BANNED";
            recordEventInternal(eventType, SecuritySeverity.CRITICAL, ip, null,
                    "SOC_AUTO".equals(b.getBlockedBy()) ? null : b.getBlockedBy(),
                    "/api/soc/block-ip", null,
                    "Reason: " + b.getReason() + (durationHours != null ? " (duration=" + durationHours + "h)" : " (permanent)"));
            return b;
        });

        log.warn("[SOC] IP {} banned by {} — reason={}", ip, entity.getBlockedBy(), entity.getReason());
        if (!"SOC_AUTO".equals(entity.getBlockedBy())) {
            logStructuredAdminAudit("IP_BAN", entity.getBlockedBy(), ip, "/api/soc/block-ip", "SUCCESS",
                    "targetIp=" + ip + " reason=" + entity.getReason() + " durationHours=" + durationHours);
        }
        return entity;
    }

    public boolean unbanIp(String ipAddress, String adminActor) {
        String ip = ipAddress.trim();
        blockedIpCache.remove(ip);
        Boolean removed = requiresNewTx().execute(status -> {
            Optional<BlockedIp> opt = blockedIpRepository.findByIpAddress(ip);
            if (opt.isEmpty()) return false;
            BlockedIp entity = opt.get();
            entity.setActive(false);
            blockedIpRepository.save(entity);
            recordEventInternal("IP_UNBANNED", SecuritySeverity.LOW, ip, null, adminActor, "/api/soc/block-ip/" + ip, null,
                    "Unbanned by " + adminActor);
            return true;
        });
        log.info("[SOC] IP {} unbanned by {}", ip, adminActor);
        logStructuredAdminAudit("IP_UNBAN", adminActor, ip, "/api/soc/block-ip/" + ip,
                Boolean.TRUE.equals(removed) ? "SUCCESS" : "NOT_FOUND", "targetIp=" + ip);
        return Boolean.TRUE.equals(removed);
    }

    // ── Sliding-window Rate Limiting ───────────────────────────────────────────

    public boolean allowRequest(String bucket,
                                String ip,
                                String path,
                                String userAgent,
                                int maxRequests,
                                long windowSeconds,
                                String violationEventType,
                                int autoBanViolationThreshold,
                                int autoBanHours) {
        long nowMs = System.currentTimeMillis();
        long cutoffMs = nowMs - (windowSeconds * 1000L);
        String key = bucket + ":" + ip;

        Deque<Long> deque = rateWindows.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoffMs) {
                deque.pollFirst();
            }
            if (deque.size() >= maxRequests) {
                int violations = recordViolation("rl:" + bucket + ":" + ip, 15 * 60_000L);
                SecuritySeverity severity = violations >= 3 ? SecuritySeverity.HIGH : SecuritySeverity.MEDIUM;
                recordEventSafe(violationEventType, severity, ip, null, null, path, userAgent,
                        "Exceeded " + maxRequests + " req/" + windowSeconds + "s (violation #" + violations + ")");
                if (autoBanViolationThreshold > 0 && violations >= autoBanViolationThreshold) {
                    try {
                        banIp(ip, "Auto-banned after " + violations + " " + violationEventType + " violations on " + path,
                                "SOC_AUTO", autoBanHours);
                    } catch (Exception e) {
                        log.warn("[SOC] Auto-ban failed for {}: {}", ip, e.getMessage());
                    }
                }
                return false;
            }
            deque.addLast(nowMs);
            return true;
        }
    }

    // ── Brute-force Login Protection (5 failures -> 15 min lockout) ────────────

    public boolean isLoginAccountLocked(String normalizedEmail) {
        if (normalizedEmail == null || normalizedEmail.isBlank()) return false;
        long now = System.currentTimeMillis();
        Long lockedUntil = lockedAccountsUntil.get(normalizedEmail);
        if (lockedUntil != null) {
            if (lockedUntil > now) {
                return true;
            }
            lockedAccountsUntil.remove(normalizedEmail, lockedUntil);
        }
        Deque<Long> deque = failedLoginByEmail.get(normalizedEmail);
        if (deque == null) return false;
        long cutoff = now - LOGIN_LOCKOUT_DURATION_MS;
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) {
                deque.pollFirst();
            }
            return deque.size() >= LOGIN_LOCKOUT_MAX_ATTEMPTS;
        }
    }

    public void recordFailedLogin(String normalizedEmail, String ip, String userAgent) {
        long now = System.currentTimeMillis();
        long cutoff = now - LOGIN_LOCKOUT_DURATION_MS;

        int emailFailures = 0;
        if (normalizedEmail != null && !normalizedEmail.isBlank()) {
            Deque<Long> emailDeque = failedLoginByEmail.computeIfAbsent(normalizedEmail, k -> new ConcurrentLinkedDeque<>());
            synchronized (emailDeque) {
                while (!emailDeque.isEmpty() && emailDeque.peekFirst() < cutoff) emailDeque.pollFirst();
                emailDeque.addLast(now);
                emailFailures = emailDeque.size();
            }
            if (emailFailures >= LOGIN_LOCKOUT_MAX_ATTEMPTS) {
                lockedAccountsUntil.put(normalizedEmail, now + LOGIN_LOCKOUT_DURATION_MS);
            }
        }

        int ipFailures = 0;
        int distinctEmails = 0;
        if (ip != null && !ip.isBlank() && !"unknown".equals(ip)) {
            Deque<Long> ipDeque = failedLoginByIp.computeIfAbsent(ip, k -> new ConcurrentLinkedDeque<>());
            synchronized (ipDeque) {
                while (!ipDeque.isEmpty() && ipDeque.peekFirst() < cutoff) ipDeque.pollFirst();
                ipDeque.addLast(now);
                ipFailures = ipDeque.size();
            }
            if (normalizedEmail != null && !normalizedEmail.isBlank()) {
                Set<String> emails = failedEmailsByIp.computeIfAbsent(ip, k -> ConcurrentHashMap.newKeySet());
                emails.add(normalizedEmail);
                distinctEmails = emails.size();
            }
        }

        if (emailFailures >= LOGIN_LOCKOUT_MAX_ATTEMPTS) {
            recordEventSafe("AUTH_BRUTE_FORCE", SecuritySeverity.HIGH, ip, null, normalizedEmail,
                    "/api/auth/login", userAgent,
                    "Account locked for 15m after " + emailFailures + " failed login attempts");
            if (isConfiguredAdminEmail(normalizedEmail)) {
                logStructuredAdminAudit("ADMIN_LOGIN", normalizedEmail, ip, "/api/auth/login", "LOCKED",
                        "Account locked for 15m after " + emailFailures + " failed attempts");
            }
        } else {
            recordEventSafe("LOGIN_FAILED", SecuritySeverity.LOW, ip, null, normalizedEmail,
                    "/api/auth/login", userAgent,
                    "Failed login attempt #" + emailFailures);
            if (isConfiguredAdminEmail(normalizedEmail)) {
                logStructuredAdminAudit("ADMIN_LOGIN", normalizedEmail, ip, "/api/auth/login", "FAILURE",
                        "Failed admin login attempt #" + emailFailures);
            }
        }

        // Only auto-ban IP on credential stuffing (many failures across 3+ distinct accounts)
        if (ipFailures >= 25 && distinctEmails >= 3) {
            try {
                banIp(ip, "Auto-banned after " + ipFailures + " failed logins across " + distinctEmails + " accounts", "SOC_AUTO", 1);
            } catch (Exception e) {
                log.warn("[SOC] Auto-ban on brute-force failed for {}: {}", ip, e.getMessage());
            }
        }
    }

    public void recordSuccessfulLogin(String normalizedEmail) {
        if (normalizedEmail != null) {
            failedLoginByEmail.remove(normalizedEmail);
            lockedAccountsUntil.remove(normalizedEmail);
        }
    }

    public void recordSuccessfulAdminLogin(User adminUser, String provider, String ip, String userAgent) {
        if (adminUser == null) return;
        String email = adminUser.getEmail();
        String path = "GOOGLE".equalsIgnoreCase(provider) ? "/api/auth/google" : "/api/auth/login";
        recordEventSafe("ADMIN_LOGIN_SUCCESS", SecuritySeverity.LOW, ip, adminUser.getId(), email,
                path, userAgent, "Admin authenticated via " + provider);
        logStructuredAdminAudit("ADMIN_LOGIN", email, ip, path, "SUCCESS", "provider=" + provider);
    }

    public void auditAdminAction(String action,
                                 String actor,
                                 String ip,
                                 String path,
                                 String result,
                                 String details,
                                 SecuritySeverity severity,
                                 boolean persistEvent) {
        logStructuredAdminAudit(action, actor, ip, path, result, details);
        if (persistEvent) {
            recordEventSafe(action, severity != null ? severity : SecuritySeverity.LOW,
                    ip, null, actor, path, null, details);
        }
    }

    private void logStructuredAdminAudit(String action,
                                         String actor,
                                         String ip,
                                         String path,
                                         String result,
                                         String details) {
        log.info("[ADMIN_AUDIT] timestamp={} ip={} user={} action={} result={} path={} details={}",
                Instant.now(),
                sanitizeLogField(ip),
                sanitizeLogField(actor),
                sanitizeLogField(action),
                sanitizeLogField(result),
                sanitizeLogField(path),
                sanitizeLogField(details));
    }

    private static String sanitizeLogField(String raw) {
        if (raw == null || raw.isBlank()) return "-";
        // Neutralize CR/LF/tabs to prevent log forging (CRLF injection)
        return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
    }

    // ── Registration Email Validation ──────────────────────────────────────────

    public void validateRegistrationEmail(String normalizedEmail, String ip, String userAgent) {
        if (!EmailValidation.isValid(normalizedEmail)) {
            throw new IllegalArgumentException("Invalid email format (expected e.g. user@gmail.com)");
        }
        if (!blockDisposableEmails) return;
        int atIdx = normalizedEmail.lastIndexOf('@');
        String domain = normalizedEmail.substring(atIdx + 1).toLowerCase(Locale.ROOT);

        Set<String> blocked = new HashSet<>(DEFAULT_BLOCKED_EMAIL_DOMAINS);
        if (extraBlockedEmailDomains != null && !extraBlockedEmailDomains.isBlank()) {
            for (String d : extraBlockedEmailDomains.split(",")) {
                String trimmed = d.trim().toLowerCase(Locale.ROOT);
                if (!trimmed.isEmpty()) blocked.add(trimmed);
            }
        }

        boolean isBlockedDomain = blocked.contains(domain)
                || domain.endsWith(".example")
                || domain.endsWith(".test")
                || domain.endsWith(".invalid")
                || domain.endsWith(".local");

        if (isBlockedDomain) {
            int violations = recordViolation("disp:" + ip, 15 * 60_000L);
            recordEventSafe("DISPOSABLE_EMAIL_BLOCKED", SecuritySeverity.MEDIUM, ip, null, normalizedEmail,
                    "/api/auth/register", userAgent,
                    "Blocked reserved/disposable email domain @" + domain + " (attempt #" + violations + ")");
            if (violations >= 5 && ip != null && !"unknown".equals(ip)) {
                try {
                    banIp(ip, "Auto-banned after " + violations + " disposable/fake email registrations (@" + domain + ")",
                            "SOC_AUTO", 24);
                } catch (Exception e) {
                    log.warn("[SOC] Auto-ban failed for {}: {}", ip, e.getMessage());
                }
            }
            throw new IllegalArgumentException("Email domain @" + domain + " is not allowed for registration");
        }
    }

    // ── Admin Verification & Bootstrap ─────────────────────────────────────────

    public boolean isConfiguredAdminEmail(String email) {
        if (email == null || email.isBlank() || adminEmailsConfig == null || adminEmailsConfig.isBlank()) {
            return false;
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(adminEmailsConfig.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .anyMatch(normalized::equals);
    }

    /**
     * Promotes a user to {@link UserRole#ADMIN} if their email is listed in {@code ADMIN_EMAILS},
     * ensuring Spring Security's {@code ROLE_ADMIN} checks recognize configured admins immediately.
     */
    public User syncConfiguredAdminRole(User user) {
        if (user == null || user.getRole() == UserRole.ADMIN) {
            return user;
        }
        if (isConfiguredAdminEmail(user.getEmail())) {
            User promoted = requiresNewTx().execute(status -> {
                User fresh = userRepository.findById(user.getId()).orElse(user);
                if (fresh.getRole() != UserRole.ADMIN) {
                    fresh.setRole(UserRole.ADMIN);
                    fresh = userRepository.save(fresh);
                    log.info("[SOC] Promoted configured admin email {} to ADMIN role", fresh.getEmail());
                }
                return fresh;
            });
            return promoted != null ? promoted : user;
        }
        return user;
    }

    public void recordUnauthorizedAdminAccess(User principal, HttpServletRequest request) {
        String ip = extractClientIp(request);
        String path = request != null ? request.getRequestURI() : "/api/admin";
        String ua = request != null ? request.getHeader("User-Agent") : null;
        String userId = principal != null ? principal.getId() : null;
        String email = principal != null ? principal.getEmail() : "anonymous";
        recordEventSafe("UNAUTHORIZED_ADMIN_ACCESS", SecuritySeverity.HIGH, ip,
                userId, email, path, ua,
                "Non-admin user attempted to access restricted admin/SOC endpoint");
        logStructuredAdminAudit("UNAUTHORIZED_ADMIN_ACCESS", email, ip, path, "DENIED",
                "Blocked by RBAC (ROLE_ADMIN required)");
    }

    @Transactional
    public boolean verifyAdminAccess(User principal, HttpServletRequest request) {
        if (principal == null) return false;
        User fresh = userRepository.findById(principal.getId()).orElse(principal);
        if (fresh.getRole() == UserRole.ADMIN) {
            return true;
        }

        if (isConfiguredAdminEmail(fresh.getEmail())) {
            fresh.setRole(UserRole.ADMIN);
            userRepository.save(fresh);
            log.info("[SOC] Promoted configured admin email {} to ADMIN role", fresh.getEmail());
            return true;
        }

        recordUnauthorizedAdminAccess(fresh, request);
        return false;
    }

    /**
     * Checks whether the given user is an admin (either via DB {@code ADMIN} role or {@code ADMIN_EMAILS}).
     */
    @Transactional(readOnly = true)
    public boolean isAdminUser(User user) {
        if (user == null) return false;
        if (user.getRole() == UserRole.ADMIN) return true;
        return isConfiguredAdminEmail(user.getEmail());
    }

    /**
     * Resolves all active admin accounts (DB {@code ADMIN} role + configured {@code ADMIN_EMAILS}).
     */
    @Transactional(readOnly = true)
    public List<User> resolveAdminUsers() {
        Map<String, User> admins = new LinkedHashMap<>();
        for (User u : userRepository.findByRole(UserRole.ADMIN)) {
            if (!u.isBot()) admins.put(u.getId(), u);
        }
        if (adminEmailsConfig != null && !adminEmailsConfig.isBlank()) {
            Arrays.stream(adminEmailsConfig.split(","))
                    .map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .filter(s -> !s.isEmpty())
                    .forEach(email -> userRepository.findByEmail(email)
                            .filter(u -> !u.isBot())
                            .ifPresent(u -> admins.putIfAbsent(u.getId(), u)));
        }
        return new ArrayList<>(admins.values());
    }

    // ── Spam Cleanup ───────────────────────────────────────────────────────────

    public Map<String, Object> purgeSpamUsersByDomain(String domain, String adminEmail, String ip) {
        String normalizedDomain = domain == null ? "" : domain.trim().toLowerCase(Locale.ROOT);
        if (normalizedDomain.startsWith("@")) normalizedDomain = normalizedDomain.substring(1);

        if (!DEFAULT_BLOCKED_EMAIL_DOMAINS.contains(normalizedDomain)) {
            throw new IllegalArgumentException("Only reserved/disposable domains can be bulk-purged (e.g. example.com)");
        }

        List<User> candidates = userRepository.findByEmailEndingWithIgnoreCase("@" + normalizedDomain);
        int deleted = 0;
        int skipped = 0;
        for (User u : candidates) {
            if (u.getRole() == UserRole.ADMIN) {
                skipped++;
                continue;
            }
            String candidateId = u.getId();
            try {
                requiresNewTx().executeWithoutResult(status -> {
                    userRepository.findById(candidateId).ifPresent(target -> {
                        userRepository.delete(target);
                        userRepository.flush();
                    });
                });
                deleted++;
            } catch (Exception e) {
                // Skip if referenced by existing messages/conversations
                skipped++;
            }
        }

        String details = "Purged " + deleted + " spam user(s) matching @" + normalizedDomain + " (skipped=" + skipped + ")";
        recordEventSafe("SPAM_USERS_PURGED", SecuritySeverity.MEDIUM, ip, null, adminEmail,
                "/api/soc/purge-spam-users", null, details);
        logStructuredAdminAudit("SPAM_USERS_PURGE", adminEmail, ip, "/api/soc/purge-spam-users", "SUCCESS", details);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("domain", normalizedDomain);
        result.put("deleted", deleted);
        result.put("skipped", skipped);
        return result;
    }

    // ── SOC Summary for Dashboard ──────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> getSocSummary() {
        Instant now = Instant.now();
        Instant last24h = now.minus(24, ChronoUnit.HOURS);

        long totalEvents24h = securityEventRepository.countByCreatedAtAfter(last24h);
        long highCritical24h = securityEventRepository.countBySeverityInAndCreatedAtAfter(
                List.of(SecuritySeverity.HIGH, SecuritySeverity.CRITICAL), last24h);

        List<BlockedIp> activeBlocked = blockedIpRepository.findByActiveTrueOrderByBlockedAtDesc().stream()
                .filter(b -> b.isCurrentlyBlocked(now))
                .toList();

        List<Map<String, Object>> topIps = new ArrayList<>();
        for (Object[] row : securityEventRepository.findTopOffendingIpsSince(last24h, PageRequest.of(0, 10))) {
            String offendingIp = (String) row[0];
            long count = ((Number) row[1]).longValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ipAddress", offendingIp);
            m.put("eventCount24h", count);
            m.put("blocked", isIpBlocked(offendingIp));
            topIps.add(m);
        }

        List<Map<String, Object>> recentEvents = securityEventRepository
                .findAllByOrderByCreatedAtDesc(PageRequest.of(0, 50))
                .stream()
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.getId());
                    m.put("eventType", e.getEventType());
                    m.put("severity", e.getSeverity().name());
                    m.put("ipAddress", e.getIpAddress() != null ? e.getIpAddress() : "");
                    m.put("email", e.getEmail() != null ? e.getEmail() : "");
                    m.put("path", e.getPath() != null ? e.getPath() : "");
                    m.put("details", e.getDetails() != null ? e.getDetails() : "");
                    m.put("createdAt", e.getCreatedAt());
                    return m;
                })
                .toList();

        List<Map<String, Object>> blockedRows = activeBlocked.stream()
                .map(b -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ipAddress", b.getIpAddress());
                    m.put("reason", b.getReason());
                    m.put("blockedBy", b.getBlockedBy());
                    m.put("blockedAt", b.getBlockedAt());
                    m.put("expiresAt", b.getExpiresAt());
                    return m;
                })
                .toList();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("events24h", totalEvents24h);
        summary.put("highCriticalAlerts24h", highCritical24h);
        summary.put("activeBlockedIpsCount", blockedRows.size());
        summary.put("disposableEmailBlockingEnabled", blockDisposableEmails);
        summary.put("topOffendingIps", topIps);
        summary.put("blockedIps", blockedRows);
        summary.put("recentEvents", recentEvents);
        return summary;
    }

    // ── Event Persistence & Cleanup ────────────────────────────────────────────

    public void recordEventSafe(String eventType,
                                SecuritySeverity severity,
                                String ip,
                                String userId,
                                String email,
                                String path,
                                String userAgent,
                                String details) {
        try {
            requiresNewTx().executeWithoutResult(status ->
                    recordEventInternal(eventType, severity, ip, userId, email, path, userAgent, details));
        } catch (Exception e) {
            log.debug("[SOC] Failed to persist security event {}: {}", eventType, e.getMessage());
        }
    }

    private void recordEventInternal(String eventType,
                                     SecuritySeverity severity,
                                     String ip,
                                     String userId,
                                     String email,
                                     String path,
                                     String userAgent,
                                     String details) {
        SecurityEvent event = SecurityEvent.builder()
                .eventType(eventType)
                .severity(severity)
                .ipAddress(truncate(ip, 64))
                .userId(userId)
                .email(truncate(email, 255))
                .path(truncate(path, 255))
                .userAgent(truncate(userAgent, 512))
                .details(details)
                .build();
        SecurityEvent saved = securityEventRepository.save(event);
        if (severity == SecuritySeverity.HIGH || severity == SecuritySeverity.CRITICAL) {
            try {
                eventPublisher.publishEvent(SocAlertEvent.builder()
                        .eventType(saved.getEventType())
                        .severity(saved.getSeverity())
                        .ipAddress(saved.getIpAddress())
                        .email(saved.getEmail())
                        .path(saved.getPath())
                        .details(saved.getDetails())
                        .createdAt(saved.getCreatedAt() != null ? saved.getCreatedAt() : Instant.now())
                        .build());
            } catch (Exception e) {
                log.debug("[SOC] Failed to publish SocAlertEvent: {}", e.getMessage());
            }
        }
    }

    private int recordViolation(String key, long windowMs) {
        long now = System.currentTimeMillis();
        long cutoff = now - windowMs;
        Deque<Long> deque = violationWindows.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) deque.pollFirst();
            deque.addLast(now);
            return deque.size();
        }
    }

    @Scheduled(fixedDelay = 300_000L)
    public void cleanupMemoryWindows() {
        long nowMs = System.currentTimeMillis();
        long cutoff = nowMs - (20 * 60_000L);
        pruneMap(rateWindows, cutoff);
        pruneMap(violationWindows, cutoff);
        pruneMap(failedLoginByEmail, cutoff);
        pruneMap(failedLoginByIp, cutoff);
        lockedAccountsUntil.entrySet().removeIf(e -> e.getValue() <= nowMs);
        failedEmailsByIp.keySet().retainAll(failedLoginByIp.keySet());
        Instant now = Instant.now();
        blockedIpCache.entrySet().removeIf(e -> e.getValue().isBefore(now));
    }

    private void pruneMap(Map<String, Deque<Long>> map, long cutoff) {
        map.entrySet().removeIf(entry -> {
            Deque<Long> d = entry.getValue();
            synchronized (d) {
                while (!d.isEmpty() && d.peekFirst() < cutoff) d.pollFirst();
                return d.isEmpty();
            }
        });
    }

    private String truncate(String val, int max) {
        if (val == null) return null;
        return val.length() > max ? val.substring(0, max) : val;
    }
}
