package org.dr.job;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.CallProperties;
import org.dr.dto.response.PendingTakeover;
import org.dr.model.CallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.dr.repository.CallSessionRepository;
import org.dr.service.CallPolicyService;
import org.dr.service.CallSessionService;
import org.dr.service.PresenceService;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
@Slf4j
public class CallSweeperJob {

    private static final List<CallSessionStatus> ACTIVE_ONLY = List.of(CallSessionStatus.ACTIVE);

    private final CallPolicyService callPolicyService;
    private final CallSessionService callSessionService;
    private final CallSessionRepository callSessionRepository;
    private final CallProperties callProperties;
    private final PresenceService presenceService;
    private final SimpMessagingTemplate messaging;

    /** "callId:userId" -> epoch millis when we first saw that participant offline. */
    private final Map<String, Long> offlineSince = new ConcurrentHashMap<>();
    private final long startedAtMillis = System.currentTimeMillis();

    // ── 1. RINGING that nobody answered ───────────────────────────────────────

    /** Expires RINGING calls and tells BOTH sides (every device of the callee stops ringing). */
    @Scheduled(fixedDelayString = "${chat.call.ringing-sweep-interval-seconds:10}000")
    public void sweepRingingCalls() {
        for (CallSession c : callSessionService.expireRingingCalls()) {
            notifyBothSides(c, CallEndReason.NO_ANSWER, "MISSED");
        }
    }

    // ── 2. ACTIVE call whose participant's socket has been gone too long ──────

    /**
     * Works with ANY client version (no app change needed): if a participant of an ACTIVE call has
     * had no WebSocket session for longer than disconnect-grace-seconds, the call is ended and the
     * other side is told. A reconnect inside the grace window cancels the countdown.
     *
     * Limitation: presence is per USER, not per device. If the same account is still connected on
     * another device, this check will not fire; the heartbeat sweep below covers that case.
     */
    @Scheduled(fixedDelay = 5000)
    public void sweepDisconnectedActiveCalls() {
        long now = System.currentTimeMillis();
        long graceMs = callProperties.getDisconnectGraceSeconds() * 1000L;

        // After a server restart the in-memory presence map is empty until clients reconnect.
        // Do not mistake that for "everybody hung up".
        if (now - startedAtMillis < graceMs * 2) {
            return;
        }

        Set<String> stillOffline = new HashSet<>();
        for (CallSession c : callSessionRepository.findByStatuses(ACTIVE_ONLY)) {
            for (String userId : List.of(c.getCallerId(), c.getReceiverId())) {
                if (presenceService.isOnline(userId)) {
                    continue;
                }
                String key = c.getId() + ":" + userId;
                stillOffline.add(key);
                long since = offlineSince.computeIfAbsent(key, k -> now);

                if (now - since >= graceMs) {
                    log.info("[CallSweeper] {} offline > {}s, ending call {}",
                            userId, callProperties.getDisconnectGraceSeconds(), c.getId());
                    callPolicyService.endCallBySystem(c.getId(), CallEndReason.DISCONNECTED)
                            .ifPresent(ended -> notifyBothSides(ended, CallEndReason.DISCONNECTED, "ENDED"));
                    break;
                }
            }
        }
        // Anyone who reconnected (or whose call ended) is dropped from the countdown map.
        offlineSince.keySet().retainAll(stillOffline);
    }

    // ── 3. ACTIVE call whose participant stopped sending CALL_HEARTBEAT ───────

    /** Only runs when chat.call.heartbeat-enforced=true (clients must send CALL_HEARTBEAT ~10s). */
    @Scheduled(fixedDelayString = "${chat.call.heartbeat-sweep-interval-seconds:10}000")
    public void sweepStaleHeartbeats() {
        if (!callProperties.isHeartbeatEnforced()) {
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now(ZoneOffset.UTC)
                .minusSeconds(callProperties.getHeartbeatTimeoutSeconds());
        for (CallSession c : callPolicyService.endStaleActiveCalls(cutoff)) {
            log.info("[CallSweeper] heartbeat timeout, ended call {}", c.getId());
            notifyBothSides(c, CallEndReason.DISCONNECTED, "ENDED");
        }
    }

    // ── 4. Pending takeover requests ──────────────────────────────────────────

    /** Sweeps expired pending takeover requests (runs every 5 seconds). */
    @Scheduled(fixedDelay = 5000)
    public void sweepPendingTakeovers() {
        List<PendingTakeover> expired = callPolicyService.sweepExpiredTakeovers();
        for (PendingTakeover t : expired) {
            log.info("[CallSweeper] Takeover request {} expired for user {}", t.getRequestId(), t.getUserId());
            sendToSingleDevice(t.getUserId(), t.getRequestingDeviceId(), Map.of(
                    "type", "CALL_TAKEOVER_RESULT",
                    "requestId", t.getRequestId(),
                    "status", "denied",
                    "activeCallId", t.getExistingCallId() != null ? t.getExistingCallId() : "",
                    "reason", "TIMEOUT"
            ));
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private void notifyBothSides(CallSession c, CallEndReason reason, String status) {
        Map<String, Object> signal = new HashMap<>();
        signal.put("type", "CALL_ENDED");
        signal.put("callId", c.getId());
        signal.put("callSessionId", c.getId());
        signal.put("callType", "PRIVATE");
        signal.put("reason", reason.name());
        signal.put("status", status);
        signal.put("fromUserId", "SERVER");

        messaging.convertAndSendToUser(c.getCallerId(), "/queue/signal", signal);
        messaging.convertAndSendToUser(c.getReceiverId(), "/queue/signal", signal);
        messaging.convertAndSend("/topic/call/" + c.getId(), signal);
    }

    private void sendToSingleDevice(String userId, String sessionId, Map<String, Object> payload) {
        if (sessionId == null || sessionId.isBlank()) {
            messaging.convertAndSendToUser(userId, "/queue/signal", payload);
            return;
        }
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setSessionId(sessionId);
        headers.setLeaveMutable(true);
        messaging.convertAndSendToUser(userId, "/queue/signal", payload, headers.getMessageHeaders());
    }
}