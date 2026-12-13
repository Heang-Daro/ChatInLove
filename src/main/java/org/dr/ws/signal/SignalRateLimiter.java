package org.dr.ws.signal;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Encapsulates WebSocket signaling rate-limiting and relay allowlist parsing (SRP).
 */
@Component
public class SignalRateLimiter {

    private static final long KEY_SYNC_WINDOW_MS = 60_000L;

    private final ConcurrentHashMap<String, Deque<Long>> keySyncBuckets = new ConcurrentHashMap<>();

    public boolean isKeySyncRateLimited(String userId, int maxPerMinute) {
        long now = System.currentTimeMillis();
        long cutoff = now - KEY_SYNC_WINDOW_MS;
        Deque<Long> bucket = keySyncBuckets.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (bucket) {
            while (!bucket.isEmpty() && bucket.peekFirst() < cutoff) {
                bucket.pollFirst();
            }
            if (bucket.size() >= Math.max(1, maxPerMinute)) {
                return true;
            }
            bucket.addLast(now);
            return false;
        }
    }

    public Set<String> parseAllowlist(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }
}
