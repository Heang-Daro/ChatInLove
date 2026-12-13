package org.dr.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.*;
import org.dr.model.CallSession;
import org.dr.model.ConversationMember;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.MessageType;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.UserRepository;
import org.dr.service.CallPolicyService;
import org.dr.service.CallSessionRegistry;
import org.dr.service.FcmService;
import org.dr.service.MessageService;
import org.dr.service.PresenceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Controller
@RequiredArgsConstructor
@Slf4j
public class SignalingController {

    private static final Set<String> SERVER_ONLY_RELAY_TYPES = Set.of(
            "INCOMING_CALL",
            "CANCEL_RINGING",
            "GROUP_CALL_STARTED",
            "CALL_SESSION_CREATED",
            "CALLEE_RINGING",
            "CALL_TAKEOVER_REQUEST",
            "CALL_TAKEOVER_PENDING",
            "CALL_TAKEOVER_RESULT",
            "CALL_ANSWER_REJECTED",
            "CALL_REJECTED_BUSY",
            "CALL_REJECTED_PERMISSION",
            "CALL_MERGED_ACTIVE",
            "CALL_HEARTBEAT_EXPIRED",
            "CALL_STILL_ACTIVE"
    );

    private final SimpMessagingTemplate messaging;
    private final CallSessionRepository callSessionRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final UserRepository userRepository;
    private final CallPolicyService callPolicyService;
    private final CallSessionRegistry callSessionRegistry;
    private final PresenceService presenceService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.dr.repository.BotRepository botRepository;
    private final FcmService fcmService;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.dr.service.UserBlockService userBlockService;

    @Value("${app.signal.mode:log}")
    private String signalMode = "log";

    @Value("${app.signal.relay-allowlist:ICE_CANDIDATE,ice-candidate,CALL_ICE_CANDIDATE,CANDIDATE,CALL_MUTE,CALL_VIDEO_TOGGLE,CALL_RINGING,ping,end-call}")
    private String relayAllowlistRaw =
            "ICE_CANDIDATE,ice-candidate,CALL_ICE_CANDIDATE,CANDIDATE,CALL_MUTE,CALL_VIDEO_TOGGLE,CALL_RINGING,ping,end-call";

    @Value("${app.signal.key-sync-max-per-minute:5}")
    private int keySyncMaxPerMinute = 5;

    private final Map<String, Deque<Instant>> keySyncRateWindows = new ConcurrentHashMap<>();

    // ── 1-to-1 signaling ─────────────────────────────────────────────────────

    @MessageMapping("/signal/{targetUserId}")
    public void relay(
            @DestinationVariable String targetUserId,
            @Payload Map<String, Object> payload,
            @Header(name = "simpSessionId", required = false) String websocketSessionId,
            Principal principal) {

        if (principal == null) {
            log.warn("[Signal] unauthenticated message dropped");
            return;
        }

        String callerId = principal.getName();
        String callerDeviceId = extractDeviceId(payload, websocketSessionId);
        payload.put("fromUserId", callerId);

        String msgType = payload.getOrDefault("type", "UNKNOWN").toString().trim();
        log.debug("[Signal] {} {} → {}", msgType, callerId, targetUserId);

        if (userBlockService != null && userBlockService.isBlocked(callerId, targetUserId)) {
            log.warn("[Signal] Blocked signal type={} between caller={} and target={}", msgType, callerId, targetUserId);
            return;
        }

        if (isServerOriginatedOnly(msgType)) {
            log.warn("[Signal] Blocked server-only signal type={} attempted by user={} toward target={}",
                    msgType, callerId, targetUserId);
            return;
        }

        switch (msgType) {
            case "CALL_OFFER" -> {
                if (!checkSignalPermission(msgType, callerId, targetUserId)) {
                    return;
                }
                handleCallOffer(callerId, callerDeviceId, targetUserId, payload);
            }
            case "CALL_ANSWER" -> handleCallAnswer(callerId, callerDeviceId, websocketSessionId, targetUserId, payload);
            case "CALL_REJECT" -> handleCallReject(callerId, callerDeviceId, websocketSessionId, targetUserId, payload);
            case "CALL_TAKEOVER_RESPONSE" -> handleTakeoverResponse(callerId, callerDeviceId, payload);
            case "CALL_CANCEL", "CALL_HANGUP", "CALL_ENDED" -> handleCallEnd(callerId, targetUserId, payload);
            case "CALL_HEARTBEAT" -> handleHeartbeat(callerId, websocketSessionId, payload);
            case "CALL_RENEGOTIATE" -> {
                if (!checkSignalPermission(msgType, callerId, targetUserId)) {
                    return;
                }
                messaging.convertAndSendToUser(targetUserId, "/queue/signal", payload);
            }
            case "E2EE_KEY_SYNC_REQUEST", "E2EE_KEY_SYNC_BUNDLE" ->
                    handleSelfKeySyncRelay(callerId, targetUserId, msgType, payload);
            default -> handleAllowlistedRelay(callerId, targetUserId, msgType, payload);
        }
    }

    private void handleSelfKeySyncRelay(String callerId,
                                        String targetUserId,
                                        String msgType,
                                        Map<String, Object> payload) {
        if (!callerId.equals(targetUserId)) {
            log.warn("[Signal] Blocked cross-user {} attempt from {} to {}", msgType, callerId, targetUserId);
            return;
        }
        if (!allowKeySyncWithinRateLimit(callerId)) {
            log.warn("[Signal] Rate-limited {} for user={} (limit={}/min)", msgType, callerId, keySyncMaxPerMinute);
            return;
        }
        messaging.convertAndSendToUser(targetUserId, "/queue/signal", payload);
    }

    private void handleAllowlistedRelay(String callerId,
                                        String targetUserId,
                                        String msgType,
                                        Map<String, Object> payload) {
        String mode = normalizeSignalMode(signalMode);
        if ("off".equals(mode)) {
            messaging.convertAndSendToUser(targetUserId, "/queue/signal", payload);
            return;
        }

        boolean allowlisted = parseRelayAllowlist().contains(msgType);
        boolean permitted = canSignal(callerId, targetUserId);

        if (!allowlisted || !permitted) {
            if ("enforce".equals(mode)) {
                log.warn("[Signal] Rejected relay type={} from={} to={} (allowlisted={}, canSignal={})",
                        msgType, callerId, targetUserId, allowlisted, permitted);
                return;
            }
            log.warn("[Signal][DRY-RUN] Would reject relay type={} from={} to={} (allowlisted={}, canSignal={})",
                    msgType, callerId, targetUserId, allowlisted, permitted);
        }
        messaging.convertAndSendToUser(targetUserId, "/queue/signal", payload);
    }

    private boolean checkSignalPermission(String msgType, String callerId, String targetUserId) {
        String mode = normalizeSignalMode(signalMode);
        if ("off".equals(mode) || canSignal(callerId, targetUserId)) {
            return true;
        }
        if ("enforce".equals(mode)) {
            log.warn("[Signal] Rejected {} from {} to {}: no shared ACCEPTED conversation",
                    msgType, callerId, targetUserId);
            return false;
        }
        log.warn("[Signal][DRY-RUN] Would reject {} from {} to {}: no shared ACCEPTED conversation",
                msgType, callerId, targetUserId);
        return true;
    }

    /**
     * Authorizes 1:1 signaling between {@code callerId} and {@code targetUserId}.
     * Allowed for self multi-device sync or peers sharing an active ACCEPTED conversation.
     * Note: a user-to-user block feature does not exist in this backend yet; integrate block checks here when added.
     */
    boolean canSignal(String callerId, String targetUserId) {
        if (callerId == null || callerId.isBlank() || targetUserId == null || targetUserId.isBlank()) {
            return false;
        }
        if (callerId.equals(targetUserId)) {
            return true;
        }
        return conversationMemberRepository.existsSharedAcceptedConversation(callerId, targetUserId);
    }

    private boolean allowKeySyncWithinRateLimit(String userId) {
        int limit = keySyncMaxPerMinute > 0 ? keySyncMaxPerMinute : 5;
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(60);
        Deque<Instant> window = keySyncRateWindows.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
                window.pollFirst();
            }
            if (window.size() >= limit) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }

    private boolean isServerOriginatedOnly(String msgType) {
        return msgType != null && SERVER_ONLY_RELAY_TYPES.contains(msgType.toUpperCase(Locale.ROOT));
    }

    private Set<String> parseRelayAllowlist() {
        if (relayAllowlistRaw == null || relayAllowlistRaw.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(relayAllowlistRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    private static String normalizeSignalMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "log";
        }
        String normalized = rawMode.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "off", "log", "enforce" -> normalized;
            default -> "log";
        };
    }

    void setSignalMode(String signalMode) {
        this.signalMode = signalMode;
    }

    void setRelayAllowlistRaw(String relayAllowlistRaw) {
        this.relayAllowlistRaw = relayAllowlistRaw;
    }

    void setKeySyncMaxPerMinute(int keySyncMaxPerMinute) {
        this.keySyncMaxPerMinute = keySyncMaxPerMinute;
    }

    // ── CALL_OFFER ────────────────────────────────────────────────────────────

    private void handleCallOffer(String callerId, String callerDeviceId, String receiverId,
                                  Map<String, Object> payload) {
        String callType = payload.getOrDefault("callType", "AUDIO").toString();
        String sdpOffer = extractSdp(payload);
        String convId = payload.getOrDefault("conversationId", "").toString();

        var targetUserOpt = userRepository.findById(receiverId);
        if (targetUserOpt.isPresent() && targetUserOpt.get().isBot()) {
            boolean allowed = botRepository != null && botRepository.findByBotUserIdWithUser(receiverId)
                    .map(org.dr.model.Bot::isAllowCalls)
                    .orElse(false);
            if (!allowed) {
                sendToSingleDevice(callerId, callerDeviceId, Map.of(
                        "type", "CALL_REJECTED_PERMISSION",
                        "reason", "BOT_CALLS_NOT_ALLOWED",
                        "targetUserId", receiverId,
                        "conversationId", convId
                ));
                return;
            }
        }
        if (convId != null && !convId.isBlank()) {
            boolean canCall = conversationMemberRepository.findByConversationIdAndUserId(convId, callerId)
                    .map(ConversationMember::isCanStartCalls)
                    .orElse(true);
            if (!canCall) {
                sendToSingleDevice(callerId, callerDeviceId, Map.of(
                        "type", "CALL_REJECTED_PERMISSION",
                        "reason", "CALL_PERMISSION_DENIED",
                        "targetUserId", receiverId,
                        "conversationId", convId
                ));
                return;
            }
        }

        // Block calling in PENDING or REJECTED private conversations
        String minId = callerId.compareTo(receiverId) < 0 ? callerId : receiverId;
        String maxId = callerId.compareTo(receiverId) < 0 ? receiverId : callerId;
        var convOpt = (convId != null && !convId.isBlank())
                ? conversationRepository.findById(convId)
                : conversationRepository.findByPrivateKey(minId + "_" + maxId);
        if (convOpt.isPresent()) {
            var convStatus = convOpt.get().getStatus();
            if (convStatus == org.dr.model.enums.ConversationStatus.PENDING
                    || convStatus == org.dr.model.enums.ConversationStatus.REJECTED) {
                sendToSingleDevice(callerId, callerDeviceId, Map.of(
                        "type", "CALL_REJECTED_PERMISSION",
                        "reason", "CHAT_REQUEST_NOT_ACCEPTED",
                        "targetUserId", receiverId,
                        "conversationId", convId != null && !convId.isBlank() ? convId : convOpt.get().getId()
                ));
                return;
            }
        }

        InitiateCallResult result = callPolicyService.initiatePrivateCall(
                callerId, callerDeviceId, receiverId, sdpOffer, callType);

        if (result.getOutcome() == InitiateCallResult.Outcome.OUTGOING_CALL_BLOCKED) {
            sendToSingleDevice(callerId, callerDeviceId, Map.of(
                    "type", "CALL_REJECTED_BUSY",
                    "reason", "OUTGOING_CALL_BLOCKED",
                    "existingCallId", result.getExistingCallId() != null ? result.getExistingCallId() : "",
                    "targetUserId", receiverId
            ));
            return;
        }

        if (result.getOutcome() == InitiateCallResult.Outcome.TAKEOVER_PENDING) {
            PendingTakeover takeover = result.getPendingTakeover();
            emitTakeoverRequest(takeover);
            return;
        }

        if (result.getOutcome() == InitiateCallResult.Outcome.GLARE_MERGED) {
            CallSession mergedSession = result.getCallSession();
            Map<String, Object> mergedSignal = new HashMap<>();
            mergedSignal.put("type", "CALL_MERGED_ACTIVE");
            mergedSignal.put("callId", mergedSession.getId());
            mergedSignal.put("callSessionId", mergedSession.getId());
            mergedSignal.put("callType", "PRIVATE");
            mergedSignal.put("fromUserId", callerId);
            mergedSignal.put("callerUserId", receiverId);
            mergedSignal.put("status", "ACTIVE");
            mergedSignal.put("sdp", mergedSession.getSdpOffer() != null ? mergedSession.getSdpOffer() : "");

            messaging.convertAndSendToUser(callerId, "/queue/signal", mergedSignal);
            messaging.convertAndSendToUser(receiverId, "/queue/signal", mergedSignal);
            messaging.convertAndSend("/topic/call/" + mergedSession.getId(), mergedSignal);
            return;
        }

        // A stale call of this account (held by a device that is gone) was ended to make room.
        notifyEndedCalls(result.getEndedCalls(), callerId);

        CallSession session = result.getCallSession();
        if (convId != null && !convId.isBlank() && !convId.equals(session.getConversationId())) {
            session.setConversationId(convId);
            callSessionRepository.save(session);
        }
        payload.put("callSessionId", session.getId());
        payload.put("callId", session.getId());
        payload.put("callerId", callerId);
        payload.put("receiverId", receiverId);
        if (result.isCallWaiting()) {
            payload.put("isCallWaiting", true);
            if (result.getExistingCallId() != null) {
                payload.put("existingCallId", result.getExistingCallId());
            }
        }

        // Tell the CALLER the real session id. Until now only the callee learned it, so the caller
        // kept using the conversationId as "callSessionId" for hang-up / heartbeat / etc.
        // Sent to all of the caller's sessions; the client matches on conversationId + deviceId.
        Map<String, Object> created = new HashMap<>();
        created.put("type", "CALL_SESSION_CREATED");
        created.put("callSessionId", session.getId());
        created.put("callId", session.getId());
        created.put("conversationId", convId);
        created.put("deviceId", callerDeviceId != null ? callerDeviceId : "");
        created.put("toUserId", receiverId);
        created.put("fromUserId", "SERVER");
        messaging.convertAndSendToUser(callerId, "/queue/signal", created);

        String callerName = callerId;
        String callerAvatar = null;
        var callerOpt = userRepository.findById(callerId);
        if (callerOpt.isPresent()) {
            callerName = callerOpt.get().getUsername();
            callerAvatar = callerOpt.get().getProfileImageUrl();
        }

        // Deliver via STOMP socket to receiver
        messaging.convertAndSendToUser(receiverId, "/queue/signal", payload);

        // Deliver INCOMING_CALL payload as well
        Map<String, Object> incomingPayload = new HashMap<>(payload);
        incomingPayload.put("type", "INCOMING_CALL");
        messaging.convertAndSendToUser(receiverId, "/queue/signal", incomingPayload);

        // Send high-priority data-only FCM push when receiver has no active WebSocket/STOMP session
        if (!presenceService.isOnline(receiverId)) {
            sendPrivateCallFcmPush(receiverId, callerId, callerName, callerAvatar,
                    session.getId(), convId, callType, extractSdpJson(payload));
        }
    }

    // ── CALL_ANSWER ───────────────────────────────────────────────────────────

    private void handleCallAnswer(String receiverId, String receiverDeviceId, String wsSessionId,
                                   String claimedCallerId, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        // Legacy client without a session id: plain relay, nothing to arbitrate.
        if (sessionId.isBlank()) {
            messaging.convertAndSendToUser(claimedCallerId, "/queue/signal", payload);
            return;
        }

        AcceptCallResult acceptResult = callPolicyService.acceptPrivateCallAtomic(sessionId, receiverId, receiverDeviceId);

        if (!acceptResult.isAccepted()) {
            // Lost the race (another device answered), or the call was cancelled / expired.
            // Tell ONLY this device. Nothing is relayed to the caller, no other call was ended,
            // and the other devices are not told to stop ringing a second time.
            log.info("[Signal] CALL_ANSWER from {} for {} refused: {}",
                    receiverId, sessionId, acceptResult.getRejectReason());
            sendToSingleDevice(receiverId, wsSessionId, Map.of(
                    "type", "CALL_ANSWER_REJECTED",
                    "callSessionId", sessionId,
                    "callId", sessionId,
                    "reason", acceptResult.getRejectReason() != null ? acceptResult.getRejectReason() : "FAILED"
            ));
            return;
        }

        // Route to the REAL caller stored in the session, not to a client-supplied id.
        String callerId = acceptResult.getCallSession() != null
                ? acceptResult.getCallSession().getCallerId()
                : claimedCallerId;

        notifyEndedCalls(acceptResult.getEndedCalls(), receiverId);
        cancelRingingOnOtherDevices(receiverId, receiverDeviceId, wsSessionId, sessionId, callerId);

        messaging.convertAndSendToUser(callerId, "/queue/signal", payload);
        messaging.convertAndSend("/topic/call/" + sessionId, payload);
    }

    // ── CALL_REJECT ───────────────────────────────────────────────────────────

    private void handleCallReject(String receiverId, String receiverDeviceId, String wsSessionId,
                                   String claimedCallerId, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        if (sessionId.isBlank()) {
            messaging.convertAndSendToUser(claimedCallerId, "/queue/signal", payload);
            return;
        }

        Optional<CallSession> rejected = callPolicyService.rejectPrivateCallIfRinging(sessionId, receiverId);
        if (rejected.isEmpty()) {
            // Already answered / ended: a late reject from a second device must not tell the
            // caller "rejected" while the call is live.
            log.debug("[Signal] CALL_REJECT from {} for {} ignored (not ringing)", receiverId, sessionId);
            return;
        }

        String callerId = rejected.get().getCallerId();
        cancelRingingOnOtherDevices(receiverId, receiverDeviceId, wsSessionId, sessionId, callerId);
        messaging.convertAndSendToUser(callerId, "/queue/signal", payload);
    }

    // ── CALL_CANCEL / CALL_HANGUP ─────────────────────────────────────────────

    private void handleCallEnd(String userId, String claimedOtherUserId, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        // Legacy client without a session id: keep the old plain relay.
        if (sessionId.isBlank()) {
            payload.put("type", "CALL_ENDED");
            messaging.convertAndSendToUser(claimedOtherUserId, "/queue/signal", payload);
            return;
        }

        Optional<CallSession> ended =
                callPolicyService.endPrivateCallIfOpenOrByPeer(sessionId, userId, claimedOtherUserId);
        if (ended.isEmpty()) {
            // Unknown session, not a participant, or already closed (e.g. by a sweeper): no
            // duplicate notification and no spoofed CALL_ENDED to an arbitrary user.
            log.debug("[Signal] {} for session {} by {} ignored (nothing to end)",
                    payload.get("type"), sessionId, userId);
            return;
        }

        CallSession s = ended.get();
        String peerId = userId.equals(s.getCallerId()) ? s.getReceiverId() : s.getCallerId();

        payload.put("type", "CALL_ENDED");
        payload.put("callSessionId", s.getId());
        payload.put("callId", s.getId());
        payload.put("reason", "NORMAL");
        // convertAndSendToUser reaches EVERY device of the peer, so a cancelled RINGING call
        // stops ringing on all of the callee's devices.
        messaging.convertAndSendToUser(peerId, "/queue/signal", payload);

        // Also send data-only FCM push if peer is offline/killed so CallKit dismisses
        if (!presenceService.isOnline(peerId)) {
            String convId = payload.getOrDefault("conversationId", "").toString();
            String cancelType = s.getAnsweredAt() == null ? "CALL_CANCELLED" : "CALL_ENDED";
            fcmService.sendCallCancelToUser(peerId, cancelType, s.getId(), convId, userId, "NORMAL");
        }
    }

    // ── CALL_HEARTBEAT ────────────────────────────────────────────────────────

    /**
     * Client sends this about every 10s while a call is ACTIVE. It is NOT relayed to the peer.
     * If the server no longer considers the call ACTIVE (ended by a sweeper, hung up elsewhere,
     * unknown id) the sending device is told so it can tear its call down instead of sitting in a
     * dead call.
     */
    private void handleHeartbeat(String userId, String wsSessionId, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }
        if (sessionId.isBlank()) return;

        boolean alive = callPolicyService.recordHeartbeat(sessionId, userId);
        if (!alive) {
            sendToSingleDevice(userId, wsSessionId, Map.of(
                    "type", "CALL_ENDED",
                    "callSessionId", sessionId,
                    "callId", sessionId,
                    "callType", "PRIVATE",
                    "reason", "NOT_ACTIVE",
                    "fromUserId", "SERVER"
            ));
        }
    }

    // ── CALL_TAKEOVER_RESPONSE ────────────────────────────────────────────────

    private void handleTakeoverResponse(String userId, String responderDeviceId, Map<String, Object> payload) {
        String requestId = payload.getOrDefault("requestId", "").toString();
        if (requestId.isBlank()) return;

        boolean approved = Boolean.parseBoolean(payload.getOrDefault("approved", false).toString());

        if (approved) {
            TakeoverApprovalResult approval = callPolicyService.approveTakeover(requestId, userId, responderDeviceId);
            if (!approval.isApproved()) {
                sendToSingleDevice(userId, responderDeviceId, Map.of(
                        "type", "CALL_TAKEOVER_RESULT",
                        "requestId", requestId,
                        "status", "denied",
                        "reason", approval.getReason() != null ? approval.getReason() : "FAILED"
                ));
                return;
            }

            notifyEndedCalls(approval.getEndedCalls(), userId);

            sendToSingleDevice(userId, responderDeviceId, Map.of(
                    "type", "CALL_TAKEOVER_RESULT",
                    "requestId", requestId,
                    "status", "approved",
                    "activeCallId", approval.getActiveCallId() != null ? approval.getActiveCallId() : "",
                    "newCallId", approval.getNewCallId() != null ? approval.getNewCallId() : ""
            ));

            if (approval.getNewPrivateCallSession() != null) {
                CallSession newSession = approval.getNewPrivateCallSession();
                Map<String, Object> offerPayload = new HashMap<>();
                offerPayload.put("type", "CALL_OFFER");
                offerPayload.put("callSessionId", newSession.getId());
                offerPayload.put("callId", newSession.getId());
                offerPayload.put("callType", newSession.getCallType().name());
                offerPayload.put("sdp", newSession.getSdpOffer() != null ? newSession.getSdpOffer() : "");
                messaging.convertAndSendToUser(newSession.getReceiverId(), "/queue/signal", offerPayload);
                if (!presenceService.isOnline(newSession.getReceiverId())) {
                    var callerOpt = userRepository.findById(userId);
                    String callerName = callerOpt.map(u -> u.getUsername()).orElse(userId);
                    String callerAvatar = callerOpt.map(u -> u.getProfileImageUrl()).orElse(null);
                    sendPrivateCallFcmPush(newSession.getReceiverId(), userId, callerName, callerAvatar,
                            newSession.getId(), "", newSession.getCallType().name(), newSession.getSdpOffer());
                }
            } else if (approval.getNewGroupCallSession() != null) {
                GroupCallSession newGroup = approval.getNewGroupCallSession();
                Map<String, Object> groupPayload = new HashMap<>();
                groupPayload.put("type", "GROUP_CALL_STARTED");
                groupPayload.put("callSessionId", newGroup.getId());
                groupPayload.put("callId", newGroup.getId());
                groupPayload.put("conversationId", newGroup.getConversationId());
                groupPayload.put("callType", newGroup.getCallType().name());
                broadcastToGroupMembers(newGroup.getConversationId(), userId, groupPayload);
                sendGroupCallFcmPush(newGroup.getConversationId(), userId, newGroup.getId(), newGroup.getCallType().name());
            }
        } else {
            TakeoverApprovalResult denial = callPolicyService.denyTakeover(requestId, userId, responderDeviceId);
            sendToSingleDevice(userId, responderDeviceId, Map.of(
                    "type", "CALL_TAKEOVER_RESULT",
                    "requestId", requestId,
                    "status", "denied",
                    "activeCallId", denial.getActiveCallId() != null ? denial.getActiveCallId() : ""
            ));
        }
    }

    // ── Group Call Signaling ──────────────────────────────────────────────────

    @MessageMapping("/signal/group/{conversationId}")
    public void broadcastGroupSignal(
            @DestinationVariable String conversationId,
            @Payload Map<String, Object> payload,
            @Header(name = "simpSessionId", required = false) String websocketSessionId,
            Principal principal) {

        if (principal == null) {
            log.warn("[Signal] unauthenticated group message dropped");
            return;
        }

        String callerId = principal.getName();
        if (conversationId == null || conversationId.isBlank()
                || !conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, callerId)) {
            log.warn("[Signal] Dropped group signal from non-member user={} on conversation={}", callerId, conversationId);
            return;
        }
        String callerDeviceId = extractDeviceId(payload, websocketSessionId);
        payload.put("fromUserId", callerId);
        payload.put("conversationId", conversationId);

        String msgType = payload.getOrDefault("type", "UNKNOWN").toString();
        log.debug("[Signal] group {} {} on conv {}", msgType, callerId, conversationId);

        if ("GROUP_CALL_STARTED".equals(msgType)) {
            handleGroupCallStarted(callerId, callerDeviceId, conversationId, payload);
        } else if ("LEAVE_CALL".equals(msgType) || "JOIN_CALL".equals(msgType)) {
            handleGroupCallMembership(callerId, callerDeviceId, conversationId, msgType, payload);
        } else {
            broadcastToGroupMembers(conversationId, callerId, payload);
        }
    }

    // ── GROUP_CALL_STARTED ────────────────────────────────────────────────────

    private void handleGroupCallStarted(String callerId, String callerDeviceId, String conversationId,
                                         Map<String, Object> payload) {
        boolean canCall = conversationMemberRepository.findByConversationIdAndUserId(conversationId, callerId)
                .map(ConversationMember::isCanStartCalls)
                .orElse(true);
        if (!canCall) {
            sendToSingleDevice(callerId, callerDeviceId, Map.of(
                    "type", "CALL_REJECTED_PERMISSION",
                    "reason", "CALL_PERMISSION_DENIED",
                    "conversationId", conversationId
            ));
            return;
        }
        String callType = payload.getOrDefault("callType", "AUDIO").toString();

        InitiateGroupCallResult result = callPolicyService.initiateGroupCall(
                conversationId, callerId, callerDeviceId, callType);

        if (result.getOutcome() == InitiateGroupCallResult.Outcome.OUTGOING_CALL_BLOCKED) {
            sendToSingleDevice(callerId, callerDeviceId, Map.of(
                    "type", "CALL_REJECTED_BUSY",
                    "reason", "OUTGOING_CALL_BLOCKED",
                    "conversationId", conversationId
            ));
            return;
        }

        if (result.getOutcome() == InitiateGroupCallResult.Outcome.TAKEOVER_PENDING) {
            PendingTakeover takeover = result.getPendingTakeover();
            emitTakeoverRequest(takeover);
            return;
        }

        GroupCallSession gcs = result.getGroupCallSession();
        payload.put("callSessionId", gcs.getId());
        payload.put("callId", gcs.getId());
        payload.put("activeParticipants", gcs.getActiveParticipantIds());

        if (result.getOutcome() == InitiateGroupCallResult.Outcome.REUSED) {
            payload.put("reusedSession", true);
            sendToSingleDevice(callerId, callerDeviceId, payload);
            return;
        }

        // Persist GROUP_CALL_INVITE message in timeline
        try {
            SendMessageRequest msgReq = new SendMessageRequest(
                    "GROUP_CALL:" + gcs.getId() + ":" + callType,
                    MessageType.CALL
            );
            messageService.sendMessage(conversationId, callerId, msgReq);
        } catch (Exception e) {
            log.warn("[Signal] could not persist GROUP_CALL_INVITE: {}", e.getMessage());
        }

        broadcastToGroupMembers(conversationId, callerId, payload);
        sendGroupCallFcmPush(conversationId, callerId, gcs.getId(), callType);
    }

    // ── JOIN_CALL / LEAVE_CALL ────────────────────────────────────────────────

    private void handleGroupCallMembership(String userId, String userDeviceId, String conversationId,
                                            String type, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        if (!sessionId.isBlank()) {
            if ("JOIN_CALL".equals(type)) {
                JoinGroupCallResult result = callPolicyService.joinGroupCallAtomic(sessionId, userId, userDeviceId);
                notifyEndedCalls(result.getEndedCalls(), userId);
                if (result.getGroupCallSession() != null) {
                    payload.put("activeParticipants", result.getGroupCallSession().getActiveParticipantIds());
                }
            } else {
                callPolicyService.leaveGroupCall(sessionId, userId, userDeviceId)
                        .ifPresent(s -> {
                            payload.put("activeParticipants", s.getActiveParticipantIds());
                            payload.put("callEnded", s.getStatus() == org.dr.model.enums.CallSessionStatus.ENDED);
                        });
            }
        }
        broadcastToGroupMembers(conversationId, userId, payload);
        if ("JOIN_CALL".equals(type)) {
            String callerTarget = payload.getOrDefault("targetCallerId", "").toString();
            if (!callerTarget.isBlank() && !callerTarget.equals(userId)) {
                messaging.convertAndSendToUser(callerTarget, "/queue/signal", payload);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void emitTakeoverRequest(PendingTakeover takeover) {
        sendToSingleDevice(takeover.getUserId(), takeover.getCurrentDeviceId(), Map.of(
                "type", "CALL_TAKEOVER_REQUEST",
                "requestId", takeover.getRequestId(),
                "fromDeviceId", takeover.getRequestingDeviceId(),
                "toDeviceId", takeover.getCurrentDeviceId(),
                "existingCallId", takeover.getExistingCallId() != null ? takeover.getExistingCallId() : "",
                "existingCallType", takeover.getExistingCallType() != null ? takeover.getExistingCallType() : "PRIVATE",
                "newCallId", takeover.getTargetId() != null ? takeover.getTargetId() : "",
                "newCallType", takeover.getNewCallType(),
                "expiresAt", takeover.getExpiresAtMillis(),
                "expiresInSeconds", 15
        ));

        sendToSingleDevice(takeover.getUserId(), takeover.getRequestingDeviceId(), Map.of(
                "type", "CALL_TAKEOVER_PENDING",
                "requestId", takeover.getRequestId(),
                "activeCallId", takeover.getExistingCallId() != null ? takeover.getExistingCallId() : "",
                "expiresInSeconds", 15
        ));
    }

    private void notifyEndedCalls(List<EndedCallNotification> endedCalls, String fromUserId) {
        if (endedCalls == null || endedCalls.isEmpty()) return;

        for (EndedCallNotification n : endedCalls) {
            Map<String, Object> signal = Map.of(
                    "type", "CALL_ENDED",
                    "callId", n.getCallId(),
                    "callSessionId", n.getCallId(),
                    "callType", n.getCallType(),
                    "reason", n.getReason() != null ? n.getReason().name() : "NORMAL",
                    "fromUserId", fromUserId
            );

            if ("PRIVATE".equalsIgnoreCase(n.getCallType()) && n.getPeerUserId() != null) {
                messaging.convertAndSendToUser(n.getPeerUserId(), "/queue/signal", signal);
            } else if ("GROUP".equalsIgnoreCase(n.getCallType()) && n.getConversationId() != null) {
                messaging.convertAndSend("/topic/conversations/" + n.getConversationId() + "/call", signal);
            }
        }
    }

    private void broadcastToGroupMembers(String conversationId, String senderUserId, Map<String, Object> payload) {
        messaging.convertAndSend("/topic/conversations/" + conversationId + "/call", payload);

        List<ConversationMember> members =
                conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId);
        for (var member : members) {
            if (member.getLeftAt() != null || member.getUser() == null) continue;
            String memberId = member.getUser().getId();
            if (memberId.equals(senderUserId)) continue;
            messaging.convertAndSendToUser(memberId, "/queue/signal", payload);
        }
    }

    private void sendPrivateCallFcmPush(String receiverId,
                                        String callerId,
                                        String callerName,
                                        String callerAvatar,
                                        String callSessionId,
                                        String conversationId,
                                        String callType,
                                        String sdpJson) {
        log.info("[Signal] Triggering high-priority data-only FCM call push to offline receiver {}", receiverId);
        boolean sent = fcmService.sendIncomingCallToUser(
                receiverId,
                "INCOMING_CALL",
                callerId,
                callerName,
                callSessionId,
                conversationId,
                callType,
                false,
                null,
                sdpJson,
                callerAvatar
        );
        if (sent) {
            messaging.convertAndSendToUser(callerId, "/queue/signal", Map.of(
                    "type", "CALLEE_RINGING",
                    "callSessionId", callSessionId,
                    "callId", callSessionId,
                    "conversationId", conversationId != null ? conversationId : "",
                    "fromUserId", receiverId
            ));
        }
    }

    private void sendGroupCallFcmPush(String conversationId,
                                      String callerId,
                                      String callSessionId,
                                      String callType) {
        var conv = conversationRepository.findById(conversationId).orElse(null);
        if (conv == null) return;

        var callerOpt = userRepository.findById(callerId);
        String callerName = callerOpt.map(u -> u.getUsername()).orElse(callerId);
        String callerAvatar = callerOpt.map(u -> u.getProfileImageUrl()).orElse(null);
        String groupName = conv.getName();

        List<ConversationMember> members =
                conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId);
        for (var member : members) {
            if (member.getLeftAt() != null || member.getUser() == null) continue;
            String memberId = member.getUser().getId();
            if (memberId.equals(callerId)) continue;
            if (presenceService.isOnline(memberId)) continue;

            log.info("[Signal] Triggering high-priority data-only FCM group call push to offline member {}", memberId);
            fcmService.sendIncomingCallToUser(
                    memberId,
                    "GROUP_CALL_STARTED",
                    callerId,
                    callerName,
                    callSessionId,
                    conversationId,
                    callType,
                    true,
                    groupName,
                    null,
                    callerAvatar
            );
        }
    }

    private String extractSdpJson(Map<String, Object> payload) {
        Object sdp = payload.get("sdp");
        if (sdp == null) return "";
        if (sdp instanceof String s) return s;
        try {
            return objectMapper.writeValueAsString(sdp);
        } catch (Exception e) {
            return extractSdp(payload);
        }
    }

    @SuppressWarnings("unchecked")
    private String extractSdp(Map<String, Object> payload) {
        Object sdp = payload.get("sdp");
        if (sdp == null) return "";
        if (sdp instanceof String s) return s;
        if (sdp instanceof Map) {
            return ((Map<String, Object>) sdp).getOrDefault("sdp", "").toString();
        }
        return sdp.toString();
    }

    private String extractDeviceId(Map<String, Object> payload, String websocketSessionId) {
        String payloadDeviceId = payload.getOrDefault("deviceId", "").toString();
        if (!payloadDeviceId.isBlank()) return payloadDeviceId;
        return websocketSessionId;
    }

    /**
     * Tells every OTHER device of the user to stop ringing.
     * The accepting device is excluded by BOTH its app-level device id and its WebSocket session
     * id: presence tracks WebSocket session ids, so when the client sends its own deviceId the old
     * check never matched and the accepting device was told to stop ringing its own call.
     */
    private void cancelRingingOnOtherDevices(String userId,
                                             String acceptedDeviceId,
                                             String acceptedWsSessionId,
                                             String callSessionId,
                                             String peerUserId) {
        boolean noDeviceId = acceptedDeviceId == null || acceptedDeviceId.isBlank();
        boolean noWsSession = acceptedWsSessionId == null || acceptedWsSessionId.isBlank();
        if (noDeviceId && noWsSession) return;

        for (String sessionId : presenceService.getActiveSessionIds(userId)) {
            if (!noDeviceId && acceptedDeviceId.equals(sessionId)) continue;
            if (!noWsSession && acceptedWsSessionId.equals(sessionId)) continue;

            SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(sessionId);
            headers.setLeaveMutable(true);
            messaging.convertAndSendToUser(userId, "/queue/signal", Map.of(
                    "type", "CANCEL_RINGING",
                    "callSessionId", callSessionId,
                    "peerUserId", peerUserId,
                    "acceptedByDeviceId", noDeviceId ? acceptedWsSessionId : acceptedDeviceId
            ), headers.getMessageHeaders());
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