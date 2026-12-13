package org.dr.service.call;

import org.dr.dto.response.PendingTakeover;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory registry for multi-device call takeover requests (SRP).
 * Guarantees atomic claim semantics so approve, deny, and expiry sweeps never race.
 */
@Component
public class PendingTakeoverRegistry {

    private final Map<String, PendingTakeover> byRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> byUserId = new ConcurrentHashMap<>();

    public PendingTakeover create(String userId,
                                  String requestingDeviceId,
                                  String currentDeviceId,
                                  String existingCallId,
                                  String existingCallType,
                                  String newCallType,
                                  String mediaType,
                                  String targetId,
                                  String sdpOffer,
                                  int timeoutSeconds) {
        String requestId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        long expiresAt = now + (timeoutSeconds * 1000L);

        PendingTakeover takeover = PendingTakeover.builder()
                .requestId(requestId)
                .userId(userId)
                .requestingDeviceId(requestingDeviceId)
                .currentDeviceId(currentDeviceId)
                .existingCallId(existingCallId)
                .existingCallType(existingCallType)
                .newCallType(newCallType)
                .mediaType(mediaType)
                .targetId(targetId)
                .sdpOffer(sdpOffer)
                .createdAtMillis(now)
                .expiresAtMillis(expiresAt)
                .build();

        String prevReqId = byUserId.put(userId, requestId);
        if (prevReqId != null) {
            byRequestId.remove(prevReqId);
        }
        byRequestId.put(requestId, takeover);
        return takeover;
    }

    public Optional<PendingTakeover> getIfValid(String requestId) {
        if (requestId == null) return Optional.empty();
        PendingTakeover takeover = byRequestId.get(requestId);
        if (takeover == null) return Optional.empty();
        if (System.currentTimeMillis() > takeover.getExpiresAtMillis()) {
            remove(requestId);
            return Optional.empty();
        }
        return Optional.of(takeover);
    }

    public void remove(String requestId) {
        if (requestId == null) return;
        PendingTakeover takeover = byRequestId.remove(requestId);
        if (takeover != null) {
            byUserId.remove(takeover.getUserId(), requestId);
        }
    }

    public Optional<PendingTakeover> claim(String requestId) {
        if (requestId == null) return Optional.empty();
        PendingTakeover takeover = byRequestId.remove(requestId);
        if (takeover == null) return Optional.empty();
        byUserId.remove(takeover.getUserId(), requestId);
        if (System.currentTimeMillis() > takeover.getExpiresAtMillis()) {
            return Optional.empty();
        }
        return Optional.of(takeover);
    }

    public List<PendingTakeover> sweepExpired() {
        long now = System.currentTimeMillis();
        List<PendingTakeover> expired = new ArrayList<>();
        for (PendingTakeover takeover : byRequestId.values()) {
            if (now > takeover.getExpiresAtMillis()) {
                expired.add(takeover);
            }
        }
        List<PendingTakeover> actuallyRemoved = new ArrayList<>();
        for (PendingTakeover t : expired) {
            if (byRequestId.remove(t.getRequestId()) != null) {
                byUserId.remove(t.getUserId(), t.getRequestId());
                actuallyRemoved.add(t);
            }
        }
        return actuallyRemoved;
    }
}
