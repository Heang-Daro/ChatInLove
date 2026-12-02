package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.CallProperties;
import org.dr.dto.response.*;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
@Slf4j
public class CallPolicyService {

    private static final List<CallSessionStatus> OPEN_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final CallSessionRepository callSessionRepo;
    private final GroupCallSessionRepository groupCallSessionRepo;
    private final CallProperties callProperties;

    private final Map<String, ReentrantLock> userLocks = new ConcurrentHashMap<>();
    private final Map<String, PendingTakeover> pendingTakeoversByRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> pendingTakeoversByUserId = new ConcurrentHashMap<>();

    // ── Locking Helpers ────────────────────────────────────────────────────────

    public ReentrantLock getLockForUser(String userId) {
        return userLocks.computeIfAbsent(userId, k -> new ReentrantLock());
    }

    public <T> T withUserLock(String userId, Supplier<T> supplier) {
        ReentrantLock lock = getLockForUser(userId);
        lock.lock();
        try {
            return supplier.get();
        } finally {
            lock.unlock();
        }
    }

    public <T> T withUserLocks(String userA, String userB, Supplier<T> supplier) {
        if (userA == null || userB == null || userA.equals(userB)) {
            return withUserLock(userA != null ? userA : userB, supplier);
        }
        List<String> sortedUsers = new ArrayList<>(List.of(userA, userB));
        Collections.sort(sortedUsers);
        ReentrantLock lock1 = getLockForUser(sortedUsers.get(0));
        ReentrantLock lock2 = getLockForUser(sortedUsers.get(1));

        lock1.lock();
        lock2.lock();
        try {
            return supplier.get();
        } finally {
            lock2.unlock();
            lock1.unlock();
        }
    }

    // ── Unified Lookup ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Optional<OpenCallInfo> findUserActiveOrRingingCall(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();

        List<CallSession> privateCalls = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        if (!privateCalls.isEmpty()) {
            CallSession c = privateCalls.get(0);
            return Optional.of(OpenCallInfo.fromPrivate(c, userId));
        }

        List<GroupCallSession> groupCalls = groupCallSessionRepo.findOpenByUserId(userId, OPEN_STATUSES);
        if (!groupCalls.isEmpty()) {
            GroupCallSession g = groupCalls.get(0);
            return Optional.of(OpenCallInfo.fromGroup(g, userId));
        }

        return Optional.empty();
    }

    @Transactional(readOnly = true)
    public List<OpenCallInfo> findAllOpenCallsForUser(String userId) {
        if (userId == null || userId.isBlank()) return List.of();

        List<OpenCallInfo> result = new ArrayList<>();
        List<CallSession> privateCalls = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession c : privateCalls) {
            result.add(OpenCallInfo.fromPrivate(c, userId));
        }
        List<GroupCallSession> groupCalls = groupCallSessionRepo.findOpenByUserId(userId, OPEN_STATUSES);
        for (GroupCallSession g : groupCalls) {
            result.add(OpenCallInfo.fromGroup(g, userId));
        }
        result.sort(Comparator.comparing(OpenCallInfo::getCreatedAt).reversed());
        return result;
    }

    // ── Private Call Initiation ────────────────────────────────────────────────

    @Transactional
    public InitiateCallResult initiatePrivateCall(String callerId,
                                                  String callerDeviceId,
                                                  String receiverId,
                                                  String sdpOffer,
                                                  String callType) {
        return withUserLocks(callerId, receiverId, () -> {
            // 1. Private glare handling: check if B already has a RINGING call to A FIRST
            List<CallSession> reverseRinging = callSessionRepo.findPrivateCallsByDirectionAndStatus(
                    receiverId, callerId, CallSessionStatus.RINGING);

            if (!reverseRinging.isEmpty()) {
                CallSession existing = reverseRinging.get(0);
                existing.setStatus(CallSessionStatus.ACTIVE);
                existing.setAnsweredAt(LocalDateTime.now(ZoneOffset.UTC));
                existing.setReceiverDeviceId(callerDeviceId);
                CallSession saved = callSessionRepo.save(existing);

                return InitiateCallResult.builder()
                        .outcome(InitiateCallResult.Outcome.GLARE_MERGED)
                        .callSession(saved)
                        .build();
            }

            // 2. Check if caller already has an open call
            Optional<OpenCallInfo> callerOpenOpt = findUserActiveOrRingingCall(callerId);
            if (callerOpenOpt.isPresent()) {
                OpenCallInfo callerOpen = callerOpenOpt.get();
                if (isSameDevice(callerDeviceId, callerOpen.getActiveDeviceId())) {
                    return InitiateCallResult.builder()
                            .outcome(InitiateCallResult.Outcome.OUTGOING_CALL_BLOCKED)
                            .blockReason("OUTGOING_CALL_BLOCKED")
                            .existingCallId(callerOpen.getCallId())
                            .build();
                } else {
                    // Multi-device takeover request
                    PendingTakeover takeover = createPendingTakeover(
                            callerId,
                            callerDeviceId,
                            callerOpen.getActiveDeviceId(),
                            callerOpen.getCallId(),
                            callerOpen.getCallType(),
                            "PRIVATE",
                            callType,
                            receiverId,
                            sdpOffer
                    );
                    return InitiateCallResult.builder()
                            .outcome(InitiateCallResult.Outcome.TAKEOVER_PENDING)
                            .pendingTakeover(takeover)
                            .existingCallId(callerOpen.getCallId())
                            .build();
                }
            }

            // 3. Incoming Call Waiting check: check if receiver B is busy
            Optional<OpenCallInfo> receiverOpenOpt = findUserActiveOrRingingCall(receiverId);
            boolean isCallWaiting = receiverOpenOpt.isPresent();
            String existingCallIdForReceiver = receiverOpenOpt.map(OpenCallInfo::getCallId).orElse(null);

            // 4. Create new private CallSession
            CallSession session = CallSession.builder()
                    .callerId(callerId)
                    .callerDeviceId(callerDeviceId)
                    .receiverId(receiverId)
                    .sdpOffer(sdpOffer)
                    .status(CallSessionStatus.RINGING)
                    .callType(CallType.valueOf(callType.toUpperCase()))
                    .expiresAt(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(callProperties.getRingingTimeoutSeconds()))
                    .build();

            CallSession saved = callSessionRepo.save(session);

            return InitiateCallResult.builder()
                    .outcome(InitiateCallResult.Outcome.CREATED)
                    .callSession(saved)
                    .isCallWaiting(isCallWaiting)
                    .existingCallId(existingCallIdForReceiver)
                    .build();
        });
    }

    // ── Group Call Initiation ──────────────────────────────────────────────────

    @Transactional
    public InitiateGroupCallResult initiateGroupCall(String conversationId,
                                                      String callerId,
                                                      String callerDeviceId,
                                                      String callType) {
        return withUserLock(callerId, () -> {
            // Check if caller already has an open call
            Optional<OpenCallInfo> callerOpenOpt = findUserActiveOrRingingCall(callerId);
            if (callerOpenOpt.isPresent()) {
                OpenCallInfo callerOpen = callerOpenOpt.get();
                if (isSameDevice(callerDeviceId, callerOpen.getActiveDeviceId())) {
                    return InitiateGroupCallResult.builder()
                            .outcome(InitiateGroupCallResult.Outcome.OUTGOING_CALL_BLOCKED)
                            .blockReason("OUTGOING_CALL_BLOCKED")
                            .build();
                } else {
                    PendingTakeover takeover = createPendingTakeover(
                            callerId,
                            callerDeviceId,
                            callerOpen.getActiveDeviceId(),
                            callerOpen.getCallId(),
                            callerOpen.getCallType(),
                            "GROUP",
                            callType,
                            conversationId,
                            null
                    );
                    return InitiateGroupCallResult.builder()
                            .outcome(InitiateGroupCallResult.Outcome.TAKEOVER_PENDING)
                            .pendingTakeover(takeover)
                            .build();
                }
            }

            // Check existing active group call for conversation
            Optional<GroupCallSession> existingOpt = groupCallSessionRepo
                    .findFirstByConversationIdAndStatusOrderByCreatedAtDesc(conversationId, CallSessionStatus.ACTIVE);

            if (existingOpt.isPresent()) {
                GroupCallSession live = existingOpt.get();
                live.getActiveParticipantIds().add(callerId);
                if (callerDeviceId != null && !callerDeviceId.isBlank()) {
                    live.getActiveParticipantDeviceIds().put(callerId, callerDeviceId);
                }
                GroupCallSession saved = groupCallSessionRepo.save(live);
                return InitiateGroupCallResult.builder()
                        .outcome(InitiateGroupCallResult.Outcome.REUSED)
                        .groupCallSession(saved)
                        .build();
            }

            // Create new group call session
            GroupCallSession session = GroupCallSession.builder()
                    .conversationId(conversationId)
                    .callerId(callerId)
                    .callerDeviceId(callerDeviceId)
                    .status(CallSessionStatus.ACTIVE)
                    .callType(CallType.valueOf(callType.toUpperCase()))
                    .build();

            session.getActiveParticipantIds().add(callerId);
            if (callerDeviceId != null && !callerDeviceId.isBlank()) {
                session.getActiveParticipantDeviceIds().put(callerId, callerDeviceId);
            }

            GroupCallSession saved = groupCallSessionRepo.save(session);
            return InitiateGroupCallResult.builder()
                    .outcome(InitiateGroupCallResult.Outcome.CREATED)
                    .groupCallSession(saved)
                    .build();
        });
    }

    // ── Atomic End-and-Accept (Private Call) ───────────────────────────────────

    @Transactional
    public AcceptCallResult acceptPrivateCallAtomic(String sessionId, String receiverId, String receiverDeviceId) {
        return withUserLock(receiverId, () -> {
            List<EndedCallNotification> endedCalls = endOpenCallsForUserExcept(receiverId, sessionId, CallEndReason.NORMAL);

            callSessionRepo.markAccepted(
                    sessionId,
                    receiverId,
                    CallSessionStatus.RINGING,
                    CallSessionStatus.ACTIVE,
                    LocalDateTime.now(ZoneOffset.UTC),
                    receiverDeviceId);

            CallSession session = callSessionRepo.findById(sessionId).orElse(null);
            return AcceptCallResult.builder()
                    .callSession(session)
                    .endedCalls(endedCalls)
                    .build();
        });
    }

    // ── Atomic End-and-Join (Group Call) ──────────────────────────────────────

    @Transactional
    public JoinGroupCallResult joinGroupCallAtomic(String sessionId, String userId, String userDeviceId) {
        return withUserLock(userId, () -> {
            List<EndedCallNotification> endedCalls = endOpenCallsForUserExcept(userId, sessionId, CallEndReason.NORMAL);

            Optional<GroupCallSession> sessionOpt = groupCallSessionRepo.findById(sessionId);
            if (sessionOpt.isEmpty()) {
                return JoinGroupCallResult.builder()
                        .groupCallSession(null)
                        .endedCalls(endedCalls)
                        .build();
            }

            GroupCallSession g = sessionOpt.get();
            g.getActiveParticipantIds().add(userId);
            if (userDeviceId != null && !userDeviceId.isBlank()) {
                g.getActiveParticipantDeviceIds().put(userId, userDeviceId);
            }
            if (userId.equals(g.getCallerId())) {
                g.setCallerDeviceId(userDeviceId);
            }
            GroupCallSession saved = groupCallSessionRepo.save(g);

            return JoinGroupCallResult.builder()
                    .groupCallSession(saved)
                    .endedCalls(endedCalls)
                    .build();
        });
    }

    // ── End Open Calls for User ────────────────────────────────────────────────

    @Transactional
    public List<EndedCallNotification> endOpenCallsForUserExcept(String userId, String keepCallId, CallEndReason reason) {
        List<EndedCallNotification> notifications = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        // 1. Private calls
        List<CallSession> privateCalls = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession c : privateCalls) {
            if (c.getId().equals(keepCallId)) continue;

            int updated = callSessionRepo.endIfOpen(
                    c.getId(),
                    OPEN_STATUSES,
                    CallSessionStatus.ENDED,
                    reason,
                    now,
                    userId);

            if (updated > 0) {
                String peerId = userId.equals(c.getCallerId()) ? c.getReceiverId() : c.getCallerId();
                notifications.add(EndedCallNotification.builder()
                        .callId(c.getId())
                        .callType("PRIVATE")
                        .peerUserId(peerId)
                        .reason(reason)
                        .build());
            }
        }

        // 2. Group calls
        List<GroupCallSession> groupCalls = groupCallSessionRepo.findOpenByUserId(userId, OPEN_STATUSES);
        for (GroupCallSession g : groupCalls) {
            if (g.getId().equals(keepCallId)) continue;

            g.getActiveParticipantIds().remove(userId);
            g.getActiveParticipantDeviceIds().remove(userId);
            if (userId.equals(g.getCallerId())) {
                g.setCallerDeviceId(null);
            }

            if (g.getActiveParticipantIds().isEmpty()) {
                g.setStatus(CallSessionStatus.ENDED);
                g.setEndedAt(now);
            }
            groupCallSessionRepo.save(g);

            notifications.add(EndedCallNotification.builder()
                    .callId(g.getId())
                    .callType("GROUP")
                    .conversationId(g.getConversationId())
                    .reason(reason)
                    .build());
        }

        return notifications;
    }

    // ── Single Call Ending & Rejection ─────────────────────────────────────────

    @Transactional
    public Optional<CallSession> endPrivateCall(String sessionId, String userId) {
        return callSessionRepo.findById(sessionId).map(s -> {
            if (!s.getCallerId().equals(userId) && !s.getReceiverId().equals(userId)) return s;
            int updated = callSessionRepo.endIfOpen(
                    sessionId,
                    OPEN_STATUSES,
                    CallSessionStatus.ENDED,
                    CallEndReason.NORMAL,
                    LocalDateTime.now(ZoneOffset.UTC),
                    userId);
            if (updated > 0) {
                s.setStatus(CallSessionStatus.ENDED);
                s.setEndReason(CallEndReason.NORMAL);
                s.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
            }
            return s;
        });
    }

    @Transactional
    public Optional<CallSession> rejectPrivateCall(String sessionId, String receiverId) {
        return callSessionRepo.findById(sessionId).map(s -> {
            if (!s.getReceiverId().equals(receiverId)) return s;
            int updated = callSessionRepo.endIfOpen(
                    sessionId,
                    List.of(CallSessionStatus.RINGING),
                    CallSessionStatus.ENDED,
                    CallEndReason.REJECTED,
                    LocalDateTime.now(ZoneOffset.UTC),
                    receiverId);
            if (updated > 0) {
                s.setStatus(CallSessionStatus.ENDED);
                s.setEndReason(CallEndReason.REJECTED);
                s.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
            }
            return s;
        });
    }

    @Transactional
    public Optional<GroupCallSession> leaveGroupCall(String sessionId, String userId, String deviceId) {
        return groupCallSessionRepo.findById(sessionId).map(g -> {
            g.getActiveParticipantIds().remove(userId);
            g.getActiveParticipantDeviceIds().remove(userId);
            if (userId.equals(g.getCallerId())) {
                g.setCallerDeviceId(null);
            }
            if (g.getActiveParticipantIds().isEmpty()) {
                g.setStatus(CallSessionStatus.ENDED);
                g.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
            }
            return groupCallSessionRepo.save(g);
        });
    }

    // ── Multi-Device Takeover Operations ───────────────────────────────────────

    public PendingTakeover createPendingTakeover(String userId,
                                                String requestingDeviceId,
                                                String currentDeviceId,
                                                String existingCallId,
                                                String existingCallType,
                                                String newCallType,
                                                String mediaType,
                                                String targetId,
                                                String sdpOffer) {
        String requestId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        long expiresAt = now + (callProperties.getTakeoverRequestTimeoutSeconds() * 1000L);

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

        // Clear previous takeover for user if any
        String prevReqId = pendingTakeoversByUserId.put(userId, requestId);
        if (prevReqId != null) {
            pendingTakeoversByRequestId.remove(prevReqId);
        }
        pendingTakeoversByRequestId.put(requestId, takeover);
        return takeover;
    }

    public Optional<PendingTakeover> getPendingTakeover(String requestId) {
        if (requestId == null) return Optional.empty();
        PendingTakeover takeover = pendingTakeoversByRequestId.get(requestId);
        if (takeover == null) return Optional.empty();
        if (System.currentTimeMillis() > takeover.getExpiresAtMillis()) {
            removePendingTakeover(requestId);
            return Optional.empty();
        }
        return Optional.of(takeover);
    }

    public void removePendingTakeover(String requestId) {
        if (requestId == null) return;
        PendingTakeover takeover = pendingTakeoversByRequestId.remove(requestId);
        if (takeover != null) {
            pendingTakeoversByUserId.remove(takeover.getUserId(), requestId);
        }
    }

    @Transactional
    public TakeoverApprovalResult approveTakeover(String requestId, String userId, String respondingDeviceId) {
        return withUserLock(userId, () -> {
            Optional<PendingTakeover> takeoverOpt = getPendingTakeover(requestId);
            if (takeoverOpt.isEmpty()) {
                return TakeoverApprovalResult.builder()
                        .approved(false)
                        .requestId(requestId)
                        .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                        .build();
            }

            PendingTakeover takeover = takeoverOpt.get();
            if (!takeover.getUserId().equals(userId)) {
                return TakeoverApprovalResult.builder()
                        .approved(false)
                        .requestId(requestId)
                        .reason("UNAUTHORIZED_TAKEOVER_USER")
                        .build();
            }

            removePendingTakeover(requestId);

            // 1. Atomically end old open call for userId
            List<EndedCallNotification> endedCalls = endOpenCallsForUserExcept(userId, null, CallEndReason.TAKEOVER);

            // 2. Start the new requested call
            if ("PRIVATE".equalsIgnoreCase(takeover.getNewCallType())) {
                InitiateCallResult initResult = initiatePrivateCall(
                        userId,
                        takeover.getRequestingDeviceId(),
                        takeover.getTargetId(),
                        takeover.getSdpOffer(),
                        takeover.getMediaType() != null ? takeover.getMediaType() : "AUDIO"
                );

                String newCallId = initResult.getCallSession() != null ? initResult.getCallSession().getId() : null;
                return TakeoverApprovalResult.builder()
                        .approved(true)
                        .requestId(requestId)
                        .activeCallId(takeover.getExistingCallId())
                        .newCallId(newCallId)
                        .newPrivateCallSession(initResult.getCallSession())
                        .endedCalls(endedCalls)
                        .build();
            } else {
                InitiateGroupCallResult initResult = initiateGroupCall(
                        takeover.getTargetId(),
                        userId,
                        takeover.getRequestingDeviceId(),
                        takeover.getMediaType() != null ? takeover.getMediaType() : "AUDIO"
                );

                String newCallId = initResult.getGroupCallSession() != null ? initResult.getGroupCallSession().getId() : null;
                return TakeoverApprovalResult.builder()
                        .approved(true)
                        .requestId(requestId)
                        .activeCallId(takeover.getExistingCallId())
                        .newCallId(newCallId)
                        .newGroupCallSession(initResult.getGroupCallSession())
                        .endedCalls(endedCalls)
                        .build();
            }
        });
    }

    public TakeoverApprovalResult denyTakeover(String requestId, String userId, String respondingDeviceId) {
        return withUserLock(userId, () -> {
            Optional<PendingTakeover> takeoverOpt = getPendingTakeover(requestId);
            if (takeoverOpt.isEmpty()) {
                return TakeoverApprovalResult.builder()
                        .approved(false)
                        .requestId(requestId)
                        .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                        .build();
            }

            PendingTakeover takeover = takeoverOpt.get();
            removePendingTakeover(requestId);

            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .activeCallId(takeover.getExistingCallId())
                    .reason("TAKEOVER_DENIED")
                    .build();
        });
    }

    public List<PendingTakeover> sweepExpiredTakeovers() {
        long now = System.currentTimeMillis();
        List<PendingTakeover> expired = new ArrayList<>();
        for (PendingTakeover takeover : pendingTakeoversByRequestId.values()) {
            if (now > takeover.getExpiresAtMillis()) {
                expired.add(takeover);
            }
        }
        for (PendingTakeover t : expired) {
            removePendingTakeover(t.getRequestId());
        }
        return expired;
    }

    // ── Helper ─────────────────────────────────────────────────────────────────

    private boolean isSameDevice(String deviceA, String deviceB) {
        return deviceA != null && !deviceA.isBlank() && deviceB != null && deviceA.equals(deviceB);
    }
}
