package org.dr.job;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.response.PendingTakeover;
import org.dr.service.CallPolicyService;
import org.dr.service.CallSessionService;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class CallSweeperJob {

    private final CallPolicyService callPolicyService;
    private final CallSessionService callSessionService;
    private final SimpMessagingTemplate messaging;

    /** Sweeps expired RINGING calls (runs every 10 seconds). */
    @Scheduled(fixedDelayString = "${chat.call.ringing-sweep-interval-seconds:10}000")
    public void sweepRingingCalls() {
        callSessionService.expireRingingCalls();
    }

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
