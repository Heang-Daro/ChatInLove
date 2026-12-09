package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.CallProperties;
import org.dr.dto.response.*;
import org.dr.exception.UnauthorizedException;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class CallPolicyService {

    private static final List<CallSessionStatus> OPEN_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final CallSessionRepository callSessionRepo;
    private final GroupCallSessionRepository groupCallSessionRepo;
    private final UserRepository userRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final CallProperties callProperties;
    private final PresenceService presenceService;

    private final Map<String, PendingTakeover> pendingTakeoversByRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> pendingTakeoversByUserId = new ConcurrentHashMap<>();

    // ── Locking ────────────────────────────────────────────────────────────────

    /**
     * Serialises all call-policy decisions for the given users.
     *
     * Uses a database row lock (SELECT ... FOR UPDATE on the users rows, in id order) instead of
     * an in-JVM ReentrantLock. Two reasons:
     *  1. A JVM lock was released when the lambda returned, but the surrounding @Transactional
     *     only commits AFTER the method returns, so another thread could read stale data in that
     *     window. A row lock is held until commit/rollback.
     *  2. It also works when more than one application instance is running.
     *
     * MUST be called from inside a transaction (all callers below are @Transactional).
     */
    private void lockUsers(String... userIds) {
        List<String> sorted = Arrays.stream(userIds)
                .filter(Objects::nonNull)
                .filter(s -> !s.isBlank())
                .distinct()
                .sorted()
                .toList();
        if (!sorted.isEmpty()) {
            userRepository.lockByIds(sorted);
        }
    }

    // ── Unified Lookup ─────────────────────────────────────────────────────────

    /** A RINGING call past its ring window is dead even if the sweeper has not marked it MISSED yet. */
    private static boolean isLive(CallSession c, Instant now) {
        return c.getStatus() != CallSessionStatus.RINGING
                || c.getExpiresAt() == null
                || c.getExpiresAt().isAfter(now);
    }

    @Transactional(readOnly = true)
    public Optional<OpenCallInfo> findUserActiveOrRingingCall(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        Instant now = Instant.now();

        List<CallSession> privateCalls = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession c : privateCalls) {
            if (isLive(c, now)) {
                return Optional.of(OpenCallInfo.fromPrivate(c, userId));
            }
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
        Instant now = Instant.now();

        List<OpenCallInfo> result = new ArrayList<>();
        List<CallSession> privateCalls = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession c : privateCalls) {
            if (isLive(c, now)) {
                result.add(OpenCallInfo.fromPrivate(c, userId));
            }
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
        lockUsers(callerId, receiverId);
        Instant now = Instant.now();

        // 1. Private glare handling: check if B already has a live RINGING call to A FIRST
        List<CallSession> reverseRinging = callSessionRepo.findPrivateCallsByDirectionAndStatus(
                receiverId, callerId, CallSessionStatus.RINGING);
        CallSession reverse = reverseRinging.stream()
                .filter(c -> c.getExpiresAt() == null || c.getExpiresAt().isAfter(now))
                .findFirst()
                .orElse(null);

        if (reverse != null) {
            reverse.setStatus(CallSessionStatus.ACTIVE);
            reverse.setAnsweredAt(now);
            reverse.setReceiverDeviceId(callerDeviceId);
            reverse.setCallerHeartbeatAt(now);
            reverse.setReceiverHeartbeatAt(now);
            CallSession saved = callSessionRepo.save(reverse);

            return InitiateCallResult.builder()
                    .outcome(InitiateCallResult.Outcome.GLARE_MERGED)
                    .callSession(saved)
                    .build();
        }

        // 2. Check if caller already has an open call
        List<EndedCallNotification> autoEnded = List.of();
        Optional<OpenCallInfo> callerOpenOpt = findUserActiveOrRingingCall(callerId);
        if (callerOpenOpt.isPresent()) {
            OpenCallInfo callerOpen = callerOpenOpt.get();
            if (isSameDevice(callerDeviceId, callerOpen.getActiveDeviceId())) {
                return InitiateCallResult.builder()
                        .outcome(InitiateCallResult.Outcome.OUTGOING_CALL_BLOCKED)
                        .blockReason("OUTGOING_CALL_BLOCKED")
                        .existingCallId(callerOpen.getCallId())
                        .build();
            } else if (hasAnotherLiveDevice(callerId)) {
                // Multi-device takeover request: another device of this account really is connected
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
            } else {
                // The call is held by a device that is no longer connected (the only live session
                // of this account is the one placing the new call). Asking that "other device"
                // to approve could only time out and the user would see "call on another device"
                // forever, so the stale call is ended and the new call goes ahead.
                log.info("[CallPolicy] Ending stale call(s) of {}: holder device {} is not connected",
                        callerId, callerOpen.getActiveDeviceId());
                autoEnded = endOpenCallsForUserExcept(callerId, null, CallEndReason.DISCONNECTED);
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
                .expiresAt(now.plusSeconds(callProperties.getRingingTimeoutSeconds()))
                .build();

        CallSession saved = callSessionRepo.save(session);

        return InitiateCallResult.builder()
                .outcome(InitiateCallResult.Outcome.CREATED)
                .callSession(saved)
                .isCallWaiting(isCallWaiting)
                .existingCallId(existingCallIdForReceiver)
                .endedCalls(autoEnded)
                .build();
    }

    // ── Group Call Initiation ──────────────────────────────────────────────────

    @Transactional
    public InitiateGroupCallResult initiateGroupCall(String conversationId,
                                                      String callerId,
                                                      String callerDeviceId,
                                                      String callType) {
        if (conversationId == null || conversationId.isBlank()
                || !conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, callerId)) {
            throw new UnauthorizedException("User is not an active member of this conversation");
        }
        lockUsers(callerId);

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
    }

    // ── Atomic Accept-then-End-Others (Private Call) ───────────────────────────

    /**
     * First-wins accept.
     *
     * Order matters: the RINGING -> ACTIVE transition is attempted FIRST. The user's other open
     * calls are ended ONLY if this request really won. Previously the other calls were ended
     * before the accept was attempted, so accepting an expired / cancelled / already-answered
     * call silently killed the user's current call.
     */
    @Transactional
    public AcceptCallResult acceptPrivateCallAtomic(String sessionId, String receiverId, String receiverDeviceId) {
        lockUsers(receiverId);
        Instant now = Instant.now();

        int updated = callSessionRepo.markAccepted(
                sessionId,
                receiverId,
                CallSessionStatus.RINGING,
                CallSessionStatus.ACTIVE,
                now,
                receiverDeviceId);

        CallSession session = callSessionRepo.findById(sessionId).orElse(null);

        if (updated == 0) {
            // Idempotent retry from the very same device that already won.
            if (session != null
                    && session.getStatus() == CallSessionStatus.ACTIVE
                    && receiverId.equals(session.getReceiverId())
                    && receiverDeviceId != null && !receiverDeviceId.isBlank()
                    && receiverDeviceId.equals(session.getReceiverDeviceId())) {
                return AcceptCallResult.builder()
                        .callSession(session)
                        .endedCalls(List.of())
                        .accepted(true)
                        .build();
            }

            String reason;
            if (session == null) {
                reason = "NOT_FOUND";
            } else if (!receiverId.equals(session.getReceiverId())) {
                reason = "NOT_RECEIVER";
            } else if (session.getStatus() == CallSessionStatus.ACTIVE) {
                reason = "ALREADY_ANSWERED";          // another device won
            } else {
                reason = "CALL_NO_LONGER_AVAILABLE";  // ended / missed / cancelled / expired
            }
            return AcceptCallResult.builder()
                    .callSession(session)
                    .endedCalls(List.of())
                    .accepted(false)
                    .rejectReason(reason)
                    .build();
        }

        List<EndedCallNotification> endedCalls = endOpenCallsForUserExcept(receiverId, sessionId, CallEndReason.NORMAL);
        return AcceptCallResult.builder()
                .callSession(session)
                .endedCalls(endedCalls)
                .accepted(true)
                .build();
    }

    // ── Atomic End-and-Join (Group Call) ──────────────────────────────────────

    @Transactional
    public JoinGroupCallResult joinGroupCallAtomic(String sessionId, String userId, String userDeviceId) {
        Optional<GroupCallSession> sessionOpt = groupCallSessionRepo.findById(sessionId);
        if (sessionOpt.isEmpty()) {
            return JoinGroupCallResult.builder()
                    .groupCallSession(null)
                    .endedCalls(List.of())
                    .build();
        }

        GroupCallSession g = sessionOpt.get();
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(g.getConversationId(), userId)) {
            throw new UnauthorizedException("User is not an active member of this conversation");
        }

        lockUsers(userId);

        List<EndedCallNotification> endedCalls = endOpenCallsForUserExcept(userId, sessionId, CallEndReason.NORMAL);

        // Reload after lock in case another transaction updated participants concurrently
        g = groupCallSessionRepo.findById(sessionId).orElse(g);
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
    }

    // ── End Open Calls for User ────────────────────────────────────────────────

    @Transactional
    public List<EndedCallNotification> endOpenCallsForUserExcept(String userId, String keepCallId, CallEndReason reason) {
        List<EndedCallNotification> notifications = new ArrayList<>();
        Instant now = Instant.now();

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

    /**
     * Ends a private call on behalf of a participant.
     *
     * @return the session ONLY if this call actually moved it to ENDED. Empty when the session
     *         does not exist, the user is not a participant, or it was already closed (so callers
     *         do not send duplicate / spoofed CALL_ENDED signals).
     */
    @Transactional
    public Optional<CallSession> endPrivateCallIfOpen(String sessionId, String userId) {
        Optional<CallSession> found = callSessionRepo.findById(sessionId);
        if (found.isEmpty()) return Optional.empty();
        CallSession s = found.get();
        if (!userId.equals(s.getCallerId()) && !userId.equals(s.getReceiverId())) return Optional.empty();

        Instant now = Instant.now();
        int updated = callSessionRepo.endIfOpen(
                sessionId,
                OPEN_STATUSES,
                CallSessionStatus.ENDED,
                CallEndReason.NORMAL,
                now,
                userId);
        if (updated == 0) return Optional.empty();

        s.setStatus(CallSessionStatus.ENDED);
        s.setEndReason(CallEndReason.NORMAL);
        s.setEndedAt(now);
        return Optional.of(s);
    }

    /**
     * Like {@link #endPrivateCallIfOpen} but tolerates clients that do not know the real session id.
     * Older clients used the conversationId as the call session id for the CALLER, so a CALL_CANCEL /
     * CALL_HANGUP carried an id that does not exist. If the id is unknown, fall back to the user's
     * open private call with {@code peerUserId}. If the id exists, no fallback is made (an
     * already-closed call must stay closed, and must not close a different call by accident).
     */
    @Transactional
    public Optional<CallSession> endPrivateCallIfOpenOrByPeer(String sessionId, String userId, String peerUserId) {
        if (sessionId != null && !sessionId.isBlank() && callSessionRepo.existsById(sessionId)) {
            return endPrivateCallIfOpen(sessionId, userId);
        }
        if (peerUserId == null || peerUserId.isBlank()) return Optional.empty();

        Instant now = Instant.now();
        for (CallSession c : callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES)) {
            if (!isLive(c, now)) continue;
            String other = userId.equals(c.getCallerId()) ? c.getReceiverId() : c.getCallerId();
            if (peerUserId.equals(other)) {
                return endPrivateCallIfOpen(c.getId(), userId);
            }
        }
        return Optional.empty();
    }

    /**
     * Rejects a RINGING call.
     *
     * @return the session ONLY if it was still RINGING and is now rejected. Empty if it was already
     *         answered / ended (so a late "reject" from a second device never cancels a live call).
     */
    @Transactional
    public Optional<CallSession> rejectPrivateCallIfRinging(String sessionId, String receiverId) {
        Optional<CallSession> found = callSessionRepo.findById(sessionId);
        if (found.isEmpty()) return Optional.empty();
        CallSession s = found.get();
        if (!receiverId.equals(s.getReceiverId())) return Optional.empty();

        Instant now = Instant.now();
        int updated = callSessionRepo.endIfOpen(
                sessionId,
                List.of(CallSessionStatus.RINGING),
                CallSessionStatus.ENDED,
                CallEndReason.REJECTED,
                now,
                receiverId);
        if (updated == 0) return Optional.empty();

        s.setStatus(CallSessionStatus.ENDED);
        s.setEndReason(CallEndReason.REJECTED);
        s.setEndedAt(now);
        return Optional.of(s);
    }

    /**
     * System-initiated end (sweepers: disconnect grace, heartbeat timeout).
     *
     * @return the session if this call ended it; empty if it was already closed by someone else.
     */
    @Transactional
    public Optional<CallSession> endCallBySystem(String sessionId, CallEndReason reason) {
        Optional<CallSession> found = callSessionRepo.findById(sessionId);
        if (found.isEmpty()) return Optional.empty();
        CallSession s = found.get();

        Instant now = Instant.now();
        int updated = callSessionRepo.endOpenById(
                sessionId, OPEN_STATUSES, CallSessionStatus.ENDED, reason, now);
        if (updated == 0) return Optional.empty();

        s.setStatus(CallSessionStatus.ENDED);
        s.setEndReason(reason);
        s.setEndedAt(now);
        return Optional.of(s);
    }

    // ── Heartbeat ──────────────────────────────────────────────────────────────

    /**
     * Records a CALL_HEARTBEAT from a participant of an ACTIVE call.
     *
     * @return false if the call is not ACTIVE any more (ended, missed, unknown, or the user is not
     *         a participant). The caller should tell the client to tear its call down.
     */
    @Transactional
    public boolean recordHeartbeat(String sessionId, String userId) {
        Instant now = Instant.now();
        int n = callSessionRepo.touchCallerHeartbeat(sessionId, userId, CallSessionStatus.ACTIVE, now);
        n += callSessionRepo.touchReceiverHeartbeat(sessionId, userId, CallSessionStatus.ACTIVE, now);
        return n > 0;
    }

    /** Ends every ACTIVE call where a participant has been silent since before {@code cutoff}. */
    @Transactional
    public List<CallSession> endStaleActiveCalls(Instant cutoff) {
        List<CallSession> ended = new ArrayList<>();
        for (CallSession c : callSessionRepo.findStaleActive(CallSessionStatus.ACTIVE, cutoff)) {
            endCallBySystem(c.getId(), CallEndReason.DISCONNECTED).ifPresent(ended::add);
        }
        return ended;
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
                g.setEndedAt(Instant.now());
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

    /**
     * Atomically claims a pending takeover: whoever removes it from the map first wins, so
     * approve / deny / expiry can never all act on the same request.
     */
    private Optional<PendingTakeover> claimPendingTakeover(String requestId) {
        if (requestId == null) return Optional.empty();
        PendingTakeover takeover = pendingTakeoversByRequestId.remove(requestId);
        if (takeover == null) return Optional.empty();
        pendingTakeoversByUserId.remove(takeover.getUserId(), requestId);
        if (System.currentTimeMillis() > takeover.getExpiresAtMillis()) {
            return Optional.empty();
        }
        return Optional.of(takeover);
    }

    @Transactional
    public TakeoverApprovalResult approveTakeover(String requestId, String userId, String respondingDeviceId) {
        lockUsers(userId);

        Optional<PendingTakeover> peek = getPendingTakeover(requestId);
        if (peek.isEmpty()) {
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                    .build();
        }
        if (!peek.get().getUserId().equals(userId)) {
            // Do NOT claim it: a different user must not be able to burn someone else's request.
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("UNAUTHORIZED_TAKEOVER_USER")
                    .build();
        }

        Optional<PendingTakeover> claimed = claimPendingTakeover(requestId);
        if (claimed.isEmpty()) {
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                    .build();
        }
        PendingTakeover takeover = claimed.get();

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
    }

    public TakeoverApprovalResult denyTakeover(String requestId, String userId, String respondingDeviceId) {
        Optional<PendingTakeover> peek = getPendingTakeover(requestId);
        if (peek.isEmpty()) {
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                    .build();
        }
        if (!peek.get().getUserId().equals(userId)) {
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("UNAUTHORIZED_TAKEOVER_USER")
                    .build();
        }

        Optional<PendingTakeover> claimed = claimPendingTakeover(requestId);
        if (claimed.isEmpty()) {
            return TakeoverApprovalResult.builder()
                    .approved(false)
                    .requestId(requestId)
                    .reason("TAKEOVER_NOT_FOUND_OR_EXPIRED")
                    .build();
        }

        return TakeoverApprovalResult.builder()
                .approved(false)
                .requestId(requestId)
                .activeCallId(claimed.get().getExistingCallId())
                .reason("TAKEOVER_DENIED")
                .build();
    }

    public List<PendingTakeover> sweepExpiredTakeovers() {
        long now = System.currentTimeMillis();
        List<PendingTakeover> expired = new ArrayList<>();
        for (PendingTakeover takeover : pendingTakeoversByRequestId.values()) {
            if (now > takeover.getExpiresAtMillis()) {
                expired.add(takeover);
            }
        }
        List<PendingTakeover> actuallyRemoved = new ArrayList<>();
        for (PendingTakeover t : expired) {
            // remove() is atomic: if approve/deny claimed it first we do not report it as expired.
            if (pendingTakeoversByRequestId.remove(t.getRequestId()) != null) {
                pendingTakeoversByUserId.remove(t.getUserId(), t.getRequestId());
                actuallyRemoved.add(t);
            }
        }
        return actuallyRemoved;
    }

    // ── Helper ─────────────────────────────────────────────────────────────────

    /**
     * True when the account has at least two live WebSocket sessions, i.e. a device other than the
     * one that is placing the new call is actually connected and could answer a takeover request.
     * (A session lingering for a few seconds after a network drop only makes this err on the safe
     * side: a takeover request is asked instead of ending the call.)
     */
    private boolean hasAnotherLiveDevice(String userId) {
        return presenceService.getActiveSessionIds(userId).size() >= 2;
    }

    private boolean isSameDevice(String deviceA, String deviceB) {
        return deviceA != null && !deviceA.isBlank() && deviceB != null && deviceA.equals(deviceB);
    }
}