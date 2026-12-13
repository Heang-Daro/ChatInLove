package org.dr.service.security;

import org.springframework.stereotype.Component;

import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Thread-safe in-memory sliding-window tracker for API rate limiting,
 * brute-force account lockouts, and credential-stuffing detection (SRP).
 */
@Component
public class SlidingWindowSecurityTracker {

    public record FailedLoginMetrics(int emailFailures, int ipFailures, int distinctEmails) {}

    private final Map<String, Deque<Long>> rateWindows = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> violationWindows = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> failedLoginByEmail = new ConcurrentHashMap<>();
    private final Map<String, Long> lockedAccountsUntil = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> failedLoginByIp = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> failedEmailsByIp = new ConcurrentHashMap<>();

    public boolean tryAcquireRequestSlot(String bucket, String ip, int maxRequests, long windowSeconds) {
        long nowMs = System.currentTimeMillis();
        long cutoffMs = nowMs - (windowSeconds * 1000L);
        String key = bucket + ":" + ip;

        Deque<Long> deque = rateWindows.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoffMs) {
                deque.pollFirst();
            }
            if (deque.size() >= maxRequests) {
                return false;
            }
            deque.addLast(nowMs);
            return true;
        }
    }

    public int recordViolation(String key, long windowMs) {
        long now = System.currentTimeMillis();
        long cutoff = now - windowMs;
        Deque<Long> deque = violationWindows.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) {
                deque.pollFirst();
            }
            deque.addLast(now);
            return deque.size();
        }
    }

    public boolean isAccountLocked(String normalizedEmail, int maxAttempts, long lockoutDurationMs) {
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
        long cutoff = now - lockoutDurationMs;
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) {
                deque.pollFirst();
            }
            return deque.size() >= maxAttempts;
        }
    }

    public FailedLoginMetrics recordFailedLogin(String normalizedEmail, String ip, int maxAttempts, long lockoutDurationMs) {
        long now = System.currentTimeMillis();
        long cutoff = now - lockoutDurationMs;

        int emailFailures = 0;
        if (normalizedEmail != null && !normalizedEmail.isBlank()) {
            Deque<Long> emailDeque = failedLoginByEmail.computeIfAbsent(normalizedEmail, k -> new ConcurrentLinkedDeque<>());
            synchronized (emailDeque) {
                while (!emailDeque.isEmpty() && emailDeque.peekFirst() < cutoff) emailDeque.pollFirst();
                emailDeque.addLast(now);
                emailFailures = emailDeque.size();
            }
            if (emailFailures >= maxAttempts) {
                lockedAccountsUntil.put(normalizedEmail, now + lockoutDurationMs);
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

        return new FailedLoginMetrics(emailFailures, ipFailures, distinctEmails);
    }

    public void clearLoginFailures(String normalizedEmail) {
        if (normalizedEmail != null) {
            failedLoginByEmail.remove(normalizedEmail);
            lockedAccountsUntil.remove(normalizedEmail);
        }
    }

    public void pruneExpiredWindows(long retentionMs) {
        long nowMs = System.currentTimeMillis();
        long cutoff = nowMs - retentionMs;
        pruneMap(rateWindows, cutoff);
        pruneMap(violationWindows, cutoff);
        pruneMap(failedLoginByEmail, cutoff);
        pruneMap(failedLoginByIp, cutoff);
        lockedAccountsUntil.entrySet().removeIf(e -> e.getValue() <= nowMs);
        failedEmailsByIp.keySet().retainAll(failedLoginByIp.keySet());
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
}
