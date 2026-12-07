package org.dr.ws;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.CallSession;
import org.dr.model.enums.CallSessionStatus;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.CallSessionRegistry;
import org.dr.service.CallSessionService;
import org.dr.service.PresenceService;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * Tracks WebSocket connect/disconnect events for user presence, missed-call recovery and
 * resuming an ACTIVE call after a reconnect.
 *
 * NOTE: ending an ACTIVE call after a long disconnect is done by CallSweeperJob
 * (sweepDisconnectedActiveCalls) so that a reconnect inside the grace window keeps the call.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PresenceEventListener {

    private final PresenceService presenceService;
    private final CallSessionService callSessionService;
    private final CallSessionRegistry callSessionRegistry;
    private final CallSessionRepository callSessionRepository;
    private final UserRepository userRepository;
    private final SimpMessagingTemplate messaging;

    @EventListener
    public void onConnected(SessionConnectedEvent event) {
        StompHeaderAccessor sha = StompHeaderAccessor.wrap(event.getMessage());
        Principal principal = sha.getUser();
        if (principal == null) return;

        String userId    = principal.getName();
        String sessionId = sha.getSessionId();

        presenceService.onConnect(userId, sessionId);

        // ── Missed call recovery ─────────────────────────────────────────
        // If there is a still-ringing call for this user, deliver it now.
        List<CallSession> pending = callSessionService.findPendingCallsForReceiver(userId);
        if (!pending.isEmpty()) {
            CallSession session = pending.get(0); // most recent
            var callerOpt = userRepository.findById(session.getCallerId());
            String callerName = callerOpt.map(u -> u.getUsername()).orElse(session.getCallerId());
            String callerAvatar = callerOpt.map(u -> u.getProfileImageUrl()).orElse("");

            log.info("[Presence] Delivering missed call {} to user {} on reconnect",
                    session.getId(), userId);
            messaging.convertAndSendToUser(userId, "/queue/signal", Map.of(
                    "type",          "CALL_OFFER",
                    "callSessionId", session.getId(),
                    "callId",        session.getId(),
                    "fromUserId",    session.getCallerId(),
                    "callerUserId",  session.getCallerId(),
                    "callerName",    callerName,
                    "avatar",        callerAvatar,
                    "callType",      session.getCallType().name(),
                    "sdp",           session.getSdpOffer() != null
                                        ? session.getSdpOffer() : "",
                    "recovered",     true  // tells Flutter this is a recovered offer
            ));
        }

        // ── Active call resume ───────────────────────────────────────────
        // The socket dropped but the call is still ACTIVE on the server (grace window not over):
        // tell ONLY the reconnecting session so the client can re-attach / do an ICE restart
        // instead of starting a brand-new call.
        List<CallSession> active = callSessionRepository.findOpenForUserOrdered(
                userId, List.of(CallSessionStatus.ACTIVE));
        if (!active.isEmpty()) {
            CallSession call = active.get(0);
            String peerId = userId.equals(call.getCallerId()) ? call.getReceiverId() : call.getCallerId();
            log.info("[Presence] User {} reconnected with ACTIVE call {}", userId, call.getId());

            SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(sessionId);
            headers.setLeaveMutable(true);
            messaging.convertAndSendToUser(userId, "/queue/signal", Map.of(
                    "type",          "CALL_STILL_ACTIVE",
                    "callSessionId", call.getId(),
                    "callId",        call.getId(),
                    "peerUserId",    peerId,
                    "callType",      call.getCallType().name()
            ), headers.getMessageHeaders());
        }
    }

    @EventListener
    public void onDisconnected(SessionDisconnectEvent event) {
        StompHeaderAccessor sha = StompHeaderAccessor.wrap(event.getMessage());
        Principal principal = sha.getUser();
        if (principal == null) return;

        String userId = principal.getName();
        String sessionId = sha.getSessionId();
        boolean cleared = callSessionRegistry.clearIfOwnedByDevice(userId, sessionId);
        if (cleared) {
            log.info("[Presence] Cleared active call lock for {} on device {} disconnect", userId, sessionId);
        }

        presenceService.onDisconnect(userId, sessionId);
    }
}