package org.dr.service;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Service
public class CallSessionRegistry {

    private static final long DEFAULT_TAKEOVER_TTL_MILLIS = 15_000L;

    private final Map<String, ActiveCallSession> sessionsByUser = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> userLocks = new ConcurrentHashMap<>();
    private final Map<String, PendingTakeoverRequest> takeoverById = new ConcurrentHashMap<>();
    private final Map<String, String> takeoverIdByUser = new ConcurrentHashMap<>();

    public Optional<String> outgoingBlockReason(String userId, String requestingDeviceId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            ActiveCallSession existing = sessionsByUser.get(userId);
            if (existing == null) {
                return Optional.empty();
            }
            if (existing.getStatus() != CallProgress.CALLING && existing.getStatus() != CallProgress.IN_CALL) {
                return Optional.empty();
            }
            if (existing.getStatus() == CallProgress.IN_CALL) {
                return Optional.of("ALREADY_IN_CALL");
            }
            if (requestingDeviceId != null && existing.getActiveDeviceId() != null
                    && !existing.getActiveDeviceId().equals(requestingDeviceId)) {
                return Optional.of("ACCOUNT_BUSY_ON_ANOTHER_DEVICE");
            }
            return Optional.of("ALREADY_IN_CALL");
        } finally {
            lock.unlock();
        }
    }

    public PrivateOfferDecision startPrivateOffer(String callerId,
                                                  String callerDeviceId,
                                                  String receiverId,
                                                  String sdpOffer,
                                                  Supplier<String> callIdSupplier) {
        return withLocks(callerId, receiverId, () -> {
            Optional<String> block = outgoingBlockReasonNoLock(callerId, callerDeviceId);
            if (block.isPresent()) {
                return PrivateOfferDecision.rejected(block.get());
            }

            ActiveCallSession receiverExisting = sessionsByUser.get(receiverId);
            if (isPrivateCollision(receiverExisting, callerId)) {
                sessionsByUser.put(callerId, ActiveCallSession.builder()
                        .callId(receiverExisting.getCallId())
                        .callType(RegistryCallType.PRIVATE)
                        .activeDeviceId(callerDeviceId)
                        .peerOrGroupId(receiverId)
                        .status(CallProgress.RINGING)
                        .pendingOfferSdp(receiverExisting.getPendingOfferSdp())
                        .build());

                return PrivateOfferDecision.collision(
                        receiverExisting.getCallId(),
                        receiverExisting.getPendingOfferSdp(),
                        receiverId);
            }

            String callId = callIdSupplier.get();

            sessionsByUser.put(callerId, ActiveCallSession.builder()
                    .callId(callId)
                    .callType(RegistryCallType.PRIVATE)
                    .activeDeviceId(callerDeviceId)
                    .peerOrGroupId(receiverId)
                    .status(CallProgress.CALLING)
                    .pendingOfferSdp(sdpOffer)
                    .build());

            boolean waiting = receiverExisting != null
                    && (receiverExisting.getStatus() == CallProgress.IN_CALL
                    || receiverExisting.getStatus() == CallProgress.CALLING);
            if (!waiting) {
                sessionsByUser.put(receiverId, ActiveCallSession.builder()
                        .callId(callId)
                        .callType(RegistryCallType.PRIVATE)
                        .activeDeviceId(receiverExisting != null ? receiverExisting.getActiveDeviceId() : null)
                        .peerOrGroupId(callerId)
                        .status(CallProgress.RINGING)
                        .pendingOfferSdp(sdpOffer)
                        .build());
            }

            return PrivateOfferDecision.started(callId, waiting);
        });
    }

    public void markPrivateAnswered(String callId, String callerId, String calleeId, String calleeDeviceId) {
        withLocks(callerId, calleeId, () -> {
            ActiveCallSession caller = sessionsByUser.get(callerId);
            if (caller != null && callId.equals(caller.getCallId())) {
                caller.setStatus(CallProgress.IN_CALL);
                sessionsByUser.put(callerId, caller);
            } else {
                sessionsByUser.put(callerId, ActiveCallSession.builder()
                        .callId(callId)
                        .callType(RegistryCallType.PRIVATE)
                        .peerOrGroupId(calleeId)
                        .status(CallProgress.IN_CALL)
                        .build());
            }

            sessionsByUser.put(calleeId, ActiveCallSession.builder()
                    .callId(callId)
                    .callType(RegistryCallType.PRIVATE)
                    .activeDeviceId(calleeDeviceId)
                    .peerOrGroupId(callerId)
                    .status(CallProgress.IN_CALL)
                    .build());
            return null;
        });
    }

    public void markPrivateEnded(String callId, String userA, String userB) {
        withLocks(userA, userB, () -> {
            removeIfMatches(userA, callId);
            removeIfMatches(userB, callId);
            return null;
        });
    }

    public void markGroupInCall(String userId, String deviceId, String callId, String conversationId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            sessionsByUser.put(userId, ActiveCallSession.builder()
                    .callId(callId)
                    .callType(RegistryCallType.GROUP)
                    .activeDeviceId(deviceId)
                    .peerOrGroupId(conversationId)
                    .status(CallProgress.IN_CALL)
                    .build());
        } finally {
            lock.unlock();
        }
    }

    public void clearGroupIfMatches(String userId, String callId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            removeIfMatches(userId, callId);
        } finally {
            lock.unlock();
        }
    }

    public boolean clearIfOwnedByDevice(String userId, String disconnectedDeviceId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            ActiveCallSession active = sessionsByUser.get(userId);
            if (active == null || active.getActiveDeviceId() == null) {
                return false;
            }
            if (!active.getActiveDeviceId().equals(disconnectedDeviceId)) {
                return false;
            }
            sessionsByUser.remove(userId);
            return true;
        } finally {
            lock.unlock();
        }
    }

    public Optional<ActiveCallSession> getActiveSession(String userId) {
        return Optional.ofNullable(sessionsByUser.get(userId));
    }

    public void clearActiveForUser(String userId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            sessionsByUser.remove(userId);
        } finally {
            lock.unlock();
        }
    }

    public Optional<PendingTakeoverRequest> createTakeoverRequest(String userId,
                                                                  String requestingDeviceId,
                                                                  String currentDeviceId,
                                                                  TakeoverIntent intent) {
        if (requestingDeviceId == null || requestingDeviceId.isBlank()
                || currentDeviceId == null || currentDeviceId.isBlank()) {
            return Optional.empty();
        }

        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            String previousId = takeoverIdByUser.get(userId);
            if (previousId != null) {
                takeoverById.remove(previousId);
            }

            PendingTakeoverRequest request = PendingTakeoverRequest.builder()
                    .requestId(UUID.randomUUID().toString())
                    .userId(userId)
                    .requestingDeviceId(requestingDeviceId)
                    .currentDeviceId(currentDeviceId)
                    .intent(intent)
                    .createdAtMillis(Instant.now().toEpochMilli())
                    .expiresAtMillis(Instant.now().toEpochMilli() + DEFAULT_TAKEOVER_TTL_MILLIS)
                    .build();

            takeoverById.put(request.getRequestId(), request);
            takeoverIdByUser.put(userId, request.getRequestId());
            return Optional.of(request);
        } finally {
            lock.unlock();
        }
    }

    public Optional<TakeoverDecision> resolveTakeover(String userId,
                                                      String requestId,
                                                      boolean approved,
                                                      String respondingDeviceId) {
        ReentrantLock lock = lockFor(userId);
        lock.lock();
        try {
            PendingTakeoverRequest request = takeoverById.get(requestId);
            if (request == null || !userId.equals(request.getUserId())) {
                return Optional.empty();
            }
            if (!requestId.equals(takeoverIdByUser.get(userId))) {
                return Optional.empty();
            }
            if (respondingDeviceId == null || !respondingDeviceId.equals(request.getCurrentDeviceId())) {
                return Optional.empty();
            }

            takeoverById.remove(requestId);
            takeoverIdByUser.remove(userId);

            if (request.getExpiresAtMillis() < Instant.now().toEpochMilli()) {
                return Optional.of(TakeoverDecision.expired(request));
            }
            return Optional.of(approved ? TakeoverDecision.approved(request) : TakeoverDecision.denied(request));
        } finally {
            lock.unlock();
        }
    }

    public long getTakeoverTtlMillis() {
        return DEFAULT_TAKEOVER_TTL_MILLIS;
    }

    private Optional<String> outgoingBlockReasonNoLock(String userId, String requestingDeviceId) {
        ActiveCallSession existing = sessionsByUser.get(userId);
        if (existing == null) {
            return Optional.empty();
        }
        if (existing.getStatus() != CallProgress.CALLING && existing.getStatus() != CallProgress.IN_CALL) {
            return Optional.empty();
        }
        if (existing.getStatus() == CallProgress.IN_CALL) {
            return Optional.of("ALREADY_IN_CALL");
        }
        if (requestingDeviceId != null && existing.getActiveDeviceId() != null
                && !existing.getActiveDeviceId().equals(requestingDeviceId)) {
            return Optional.of("ACCOUNT_BUSY_ON_ANOTHER_DEVICE");
        }
        return Optional.of("ALREADY_IN_CALL");
    }

    private void removeIfMatches(String userId, String callId) {
        ActiveCallSession existing = sessionsByUser.get(userId);
        if (existing != null && callId.equals(existing.getCallId())) {
            sessionsByUser.remove(userId);
        }
    }

    private boolean isPrivateCollision(ActiveCallSession receiverExisting, String callerId) {
        return receiverExisting != null
                && receiverExisting.getCallType() == RegistryCallType.PRIVATE
                && receiverExisting.getStatus() == CallProgress.CALLING
                && callerId.equals(receiverExisting.getPeerOrGroupId())
                && receiverExisting.getPendingOfferSdp() != null
                && !receiverExisting.getPendingOfferSdp().isBlank();
    }

    private <T> T withLocks(String userA, String userB, Supplier<T> work) {
        List<String> ordered = userA.compareTo(userB) <= 0
                ? List.of(userA, userB)
                : List.of(userB, userA);
        ReentrantLock first = lockFor(ordered.get(0));
        ReentrantLock second = lockFor(ordered.get(1));

        first.lock();
        second.lock();
        try {
            return work.get();
        } finally {
            second.unlock();
            first.unlock();
        }
    }

    private ReentrantLock lockFor(String userId) {
        return userLocks.computeIfAbsent(userId, ignored -> new ReentrantLock());
    }

    public enum RegistryCallType {
        PRIVATE,
        GROUP
    }

    public enum CallProgress {
        CALLING,
        RINGING,
        IN_CALL
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActiveCallSession {
        private String callId;
        private RegistryCallType callType;
        private String activeDeviceId;
        private String peerOrGroupId;
        private CallProgress status;
        private String pendingOfferSdp;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PrivateOfferDecision {
        private Outcome outcome;
        private String reason;
        private String callId;
        private String peerPendingOfferSdp;
        private String peerUserId;
        private boolean callWaiting;

        public static PrivateOfferDecision rejected(String reason) {
            return PrivateOfferDecision.builder()
                    .outcome(Outcome.REJECTED)
                    .reason(reason)
                    .build();
        }

        public static PrivateOfferDecision collision(String callId, String pendingSdp, String peerUserId) {
            return PrivateOfferDecision.builder()
                    .outcome(Outcome.COLLISION)
                    .callId(callId)
                    .peerPendingOfferSdp(pendingSdp)
                    .peerUserId(peerUserId)
                    .build();
        }

        public static PrivateOfferDecision started(String callId, boolean callWaiting) {
            return PrivateOfferDecision.builder()
                    .outcome(Outcome.STARTED)
                    .callId(callId)
                    .callWaiting(callWaiting)
                    .build();
        }
    }

    public enum Outcome {
        STARTED,
        COLLISION,
        REJECTED
    }

    public enum TakeoverTargetType {
        PRIVATE,
        GROUP
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TakeoverIntent {
        private TakeoverTargetType targetType;
        private String targetId;
        private String callType;
        private String sdpOffer;
        private String conversationId;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PendingTakeoverRequest {
        private String requestId;
        private String userId;
        private String requestingDeviceId;
        private String currentDeviceId;
        private long createdAtMillis;
        private long expiresAtMillis;
        private TakeoverIntent intent;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TakeoverDecision {
        private TakeoverDecisionType type;
        private PendingTakeoverRequest request;

        public static TakeoverDecision approved(PendingTakeoverRequest request) {
            return TakeoverDecision.builder().type(TakeoverDecisionType.APPROVED).request(request).build();
        }

        public static TakeoverDecision denied(PendingTakeoverRequest request) {
            return TakeoverDecision.builder().type(TakeoverDecisionType.DENIED).request(request).build();
        }

        public static TakeoverDecision expired(PendingTakeoverRequest request) {
            return TakeoverDecision.builder().type(TakeoverDecisionType.EXPIRED).request(request).build();
        }
    }

    public enum TakeoverDecisionType {
        APPROVED,
        DENIED,
        EXPIRED
    }
}