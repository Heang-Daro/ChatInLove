package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Business logic for 1-to-1 and group call session lifecycle.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CallSessionService {

    private static final List<CallSessionStatus> OPEN_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final CallSessionRepository callSessionRepo;
    private final GroupCallSessionRepository groupCallSessionRepo;

    // ── 1-to-1 call sessions ──────────────────────────────────────────────────

    @Transactional
    public CallSession createCallSession(String callerId, String receiverId,
                                         String sdpOffer, String callType) {
        return createCallSession(callerId, null, receiverId, sdpOffer, callType);
    }

    @Transactional
    public CallSession createCallSession(String callerId, String callerDeviceId, String receiverId,
                                         String sdpOffer, String callType) {
        CallSession session = CallSession.builder()
                .callerId(callerId)
                .callerDeviceId(callerDeviceId)
                .receiverId(receiverId)
                .sdpOffer(sdpOffer)
                .status(CallSessionStatus.RINGING)
                .callType(CallType.valueOf(callType.toUpperCase()))
                .build();
        return callSessionRepo.save(session);
    }

    @Transactional
    public Optional<CallSession> acceptCall(String sessionId, String receiverId) {
        return acceptCall(sessionId, receiverId, null);
    }

    @Transactional
    public Optional<CallSession> acceptCall(String sessionId, String receiverId, String receiverDeviceId) {
        endOpenCallsForUserExcept(receiverId, sessionId, CallEndReason.NORMAL);
        callSessionRepo.markAccepted(
                sessionId,
                receiverId,
                CallSessionStatus.RINGING,
                CallSessionStatus.ACTIVE,
                LocalDateTime.now(ZoneOffset.UTC),
                receiverDeviceId);
        return callSessionRepo.findById(sessionId);
    }

    @Transactional
    public Optional<CallSession> endCall(String sessionId, String userId) {
        return callSessionRepo.findById(sessionId).map(s -> {
            if (!s.getCallerId().equals(userId) && !s.getReceiverId().equals(userId)) return s;
            if (s.getStatus() == CallSessionStatus.ENDED) return s;
            s.setStatus(CallSessionStatus.ENDED);
            s.setEndReason(CallEndReason.NORMAL);
            s.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
            return callSessionRepo.save(s);
        });
    }

    @Transactional
    public Optional<CallSession> rejectCall(String sessionId, String receiverId) {
        return callSessionRepo.findById(sessionId).map(s -> {
            if (!s.getReceiverId().equals(receiverId)) return s;
            if (s.getStatus() != CallSessionStatus.RINGING) return s;
            s.setStatus(CallSessionStatus.ENDED);
            s.setEndReason(CallEndReason.REJECTED);
            s.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
            return callSessionRepo.save(s);
        });
    }

    /** Called when a user (re)connects to check for a missed ringing call. */
    @Transactional(readOnly = true)
    public List<CallSession> findPendingCallsForReceiver(String receiverId) {
        return callSessionRepo.findPendingForReceiver(receiverId,
                CallSessionStatus.RINGING,
                LocalDateTime.now(ZoneOffset.UTC));
    }

    @Transactional(readOnly = true)
    public Optional<CallSession> findLatestRingingPrivateCall(String callerId, String receiverId) {
        List<CallSession> calls = callSessionRepo.findPrivateCallsByDirectionAndStatus(
                callerId,
                receiverId,
                CallSessionStatus.RINGING);
        if (calls.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(calls.get(0));
    }

    // ── Group call sessions ───────────────────────────────────────────────────

    @Transactional
    public GroupCallSession createGroupCallSession(String conversationId,
                                                    String callerId, String callType) {
        return createGroupCallSession(conversationId, callerId, null, callType);
    }

    @Transactional
    public GroupCallSession createGroupCallSession(String conversationId,
                                                   String callerId,
                                                   String callerDeviceId,
                                                   String callType) {
        GroupCallSession session = GroupCallSession.builder()
                .conversationId(conversationId)
                .callerId(callerId)
                .callerDeviceId(callerDeviceId)
                .status(CallSessionStatus.ACTIVE)
                .callType(CallType.valueOf(callType.toUpperCase()))
                .build();
        session.getActiveParticipantIds().add(callerId);
        return groupCallSessionRepo.save(session);
    }

    @Transactional
    public Optional<GroupCallSession> participantJoined(String sessionId, String userId) {
        return participantJoined(sessionId, userId, null);
    }

    @Transactional
    public Optional<GroupCallSession> participantJoined(String sessionId, String userId, String userDeviceId) {
        endOpenCallsForUserExcept(userId, sessionId, CallEndReason.NORMAL);
        return groupCallSessionRepo.findById(sessionId).map(s -> {
            s.getActiveParticipantIds().add(userId);
            s.getActiveParticipantDeviceIds().put(userId, userDeviceId);
            if (s.getCallerId().equals(userId)) {
                s.setCallerDeviceId(userDeviceId);
            }
            return groupCallSessionRepo.save(s);
        });
    }

    @Transactional
    public Optional<GroupCallSession> participantLeft(String sessionId, String userId) {
        return groupCallSessionRepo.findById(sessionId).map(s -> {
            s.getActiveParticipantIds().remove(userId);
            s.getActiveParticipantDeviceIds().remove(userId);
            // Only end the session when ALL participants have left.
            // Require the session to be at least 30 s old so that the caller
            // leaving before anyone joins does not instantly close the call.
            if (s.getActiveParticipantIds().isEmpty()) {
                boolean tooNew = s.getCreatedAt() != null &&
                        s.getCreatedAt().plusSeconds(30)
                                .isAfter(LocalDateTime.now(ZoneOffset.UTC));
                if (!tooNew) {
                    s.setStatus(CallSessionStatus.ENDED);
                    s.setEndedAt(LocalDateTime.now(ZoneOffset.UTC));
                }
            }
            return groupCallSessionRepo.save(s);
        });
    }

    public Optional<GroupCallSession> findActiveGroupCall(String conversationId) {
        return groupCallSessionRepo
                .findFirstByConversationIdAndStatusOrderByCreatedAtDesc(
                        conversationId, CallSessionStatus.ACTIVE);
    }

    @Transactional(readOnly = true)
    public Optional<UserOpenCall> findUserActiveOrRingingCall(String userId) {
        return findAllOpenCallsForUser(userId).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public List<UserOpenCall> findAllOpenCallsForUser(String userId) {
        List<UserOpenCall> allOpen = new ArrayList<>();

        List<CallSession> privateOpen = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession call : privateOpen) {
            String activeDeviceId = userId.equals(call.getCallerId())
                    ? call.getCallerDeviceId()
                    : call.getReceiverDeviceId();
            String peerUserId = userId.equals(call.getCallerId()) ? call.getReceiverId() : call.getCallerId();
            allOpen.add(UserOpenCall.privateCall(call.getId(), call.getStatus(), activeDeviceId, peerUserId, call.getCreatedAt()));
        }

        List<GroupCallSession> groupOpen = groupCallSessionRepo.findOpenByUserId(userId, OPEN_STATUSES);
        for (GroupCallSession call : groupOpen) {
            String activeDeviceId = call.getActiveParticipantDeviceIds().get(userId);
            allOpen.add(UserOpenCall.groupCall(call.getId(), call.getStatus(), activeDeviceId, call.getConversationId(), call.getCreatedAt()));
        }

        allOpen.sort(Comparator.comparing(UserOpenCall::getCreatedAt).reversed());
        return allOpen;
    }

    @Transactional
    public List<UserOpenCall> closeAllOpenCallsForUser(String userId, CallEndReason reason) {
        List<UserOpenCall> previousOpen = findAllOpenCallsForUser(userId);
        if (previousOpen.isEmpty()) {
            return List.of();
        }
        endOpenCallsForUserExcept(userId, null, reason);
        return previousOpen;
    }

    @Transactional
    public void endOpenCallsForUserExcept(String userId, String keepCallId, CallEndReason reason) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        List<CallSession> privateOpen = callSessionRepo.findOpenForUserOrdered(userId, OPEN_STATUSES);
        for (CallSession call : privateOpen) {
            if (call.getId().equals(keepCallId)) {
                continue;
            }
            callSessionRepo.endIfOpen(
                    call.getId(),
                    OPEN_STATUSES,
                    CallSessionStatus.ENDED,
                    reason,
                    now,
                    userId);
        }

        List<GroupCallSession> groupOpen = groupCallSessionRepo.findOpenByUserId(userId, OPEN_STATUSES);
        for (GroupCallSession call : groupOpen) {
            if (call.getId().equals(keepCallId)) {
                continue;
            }

            call.getActiveParticipantIds().remove(userId);
            call.getActiveParticipantDeviceIds().remove(userId);
            if (call.getCallerId().equals(userId)) {
                call.setCallerDeviceId(null);
            }
            if (call.getActiveParticipantIds().isEmpty()) {
                call.setStatus(CallSessionStatus.ENDED);
                call.setEndedAt(now);
            }
            groupCallSessionRepo.save(call);
        }
    }

    public enum OpenCallSource {
        PRIVATE,
        GROUP
    }

    public static class UserOpenCall {
        private final OpenCallSource source;
        private final String callId;
        private final CallSessionStatus status;
        private final String activeDeviceId;
        private final String peerOrConversationId;
        private final LocalDateTime createdAt;

        private UserOpenCall(OpenCallSource source,
                             String callId,
                             CallSessionStatus status,
                             String activeDeviceId,
                             String peerOrConversationId,
                             LocalDateTime createdAt) {
            this.source = source;
            this.callId = callId;
            this.status = status;
            this.activeDeviceId = activeDeviceId;
            this.peerOrConversationId = peerOrConversationId;
            this.createdAt = createdAt;
        }

        public static UserOpenCall privateCall(String callId,
                                               CallSessionStatus status,
                                               String activeDeviceId,
                                               String peerUserId,
                                               LocalDateTime createdAt) {
            return new UserOpenCall(OpenCallSource.PRIVATE, callId, status, activeDeviceId, peerUserId, createdAt);
        }

        public static UserOpenCall groupCall(String callId,
                                             CallSessionStatus status,
                                             String activeDeviceId,
                                             String conversationId,
                                             LocalDateTime createdAt) {
            return new UserOpenCall(OpenCallSource.GROUP, callId, status, activeDeviceId, conversationId, createdAt);
        }

        public OpenCallSource getSource() {
            return source;
        }

        public String getCallId() {
            return callId;
        }

        public CallSessionStatus getStatus() {
            return status;
        }

        public String getActiveDeviceId() {
            return activeDeviceId;
        }

        public String getPeerOrConversationId() {
            return peerOrConversationId;
        }

        public LocalDateTime getCreatedAt() {
            return createdAt;
        }
    }

    // ── Ringing expiry ────────────────────────────────────────────────────────

    /**
     * Marks RINGING calls that passed their ring window as MISSED and returns exactly the calls
     * THIS invocation expired, so the caller (CallSweeperJob) can notify both participants.
     * Scheduling lives in CallSweeperJob only (it used to also be scheduled here, so the same
     * work ran twice).
     */
    @Transactional
    public List<CallSession> expireRingingCalls() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<CallSession> expired = new ArrayList<>();
        for (CallSession c : callSessionRepo.findExpiredRinging(CallSessionStatus.RINGING, now)) {
            int updated = callSessionRepo.markMissedIfRinging(
                    c.getId(),
                    CallSessionStatus.RINGING,
                    CallSessionStatus.MISSED,
                    CallEndReason.NO_ANSWER,
                    now);
            if (updated > 0) {
                expired.add(c);
            }
        }
        if (!expired.isEmpty()) log.info("[CallSession] Expired {} ringing call(s)", expired.size());
        return expired;
    }
}