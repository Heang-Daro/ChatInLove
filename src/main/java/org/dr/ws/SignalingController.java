package org.dr.ws;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.*;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.MessageType;
import org.dr.repository.ConversationRepository;
import org.dr.repository.UserRepository;
import org.dr.service.CallPolicyService;
import org.dr.service.CallSessionRegistry;
import org.dr.service.FcmService;
import org.dr.service.MessageService;
import org.dr.service.PresenceService;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Controller
@RequiredArgsConstructor
@Slf4j
public class SignalingController {

    private final SimpMessagingTemplate messaging;
    private final ConversationRepository conversationRepository;
    private final UserRepository userRepository;
    private final CallPolicyService callPolicyService;
    private final CallSessionRegistry callSessionRegistry;
    private final PresenceService presenceService;
    private final FcmService fcmService;
    private final MessageService messageService;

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

        String msgType = payload.getOrDefault("type", "UNKNOWN").toString();
        log.debug("[Signal] {} {} → {}", msgType, callerId, targetUserId);

        switch (msgType) {
            case "CALL_OFFER" -> handleCallOffer(callerId, callerDeviceId, targetUserId, payload);
            case "CALL_ANSWER" -> handleCallAnswer(callerId, callerDeviceId, targetUserId, payload);
            case "CALL_REJECT" -> handleCallReject(callerId, callerDeviceId, targetUserId, payload);
            case "CALL_TAKEOVER_RESPONSE" -> handleTakeoverResponse(callerId, callerDeviceId, payload);
            case "CALL_CANCEL", "CALL_HANGUP", "CALL_ENDED" -> handleCallEnd(callerId, targetUserId, payload);
            default -> messaging.convertAndSendToUser(targetUserId, "/queue/signal", payload);
        }
    }

    // ── CALL_OFFER ────────────────────────────────────────────────────────────

    private void handleCallOffer(String callerId, String callerDeviceId, String receiverId,
                                  Map<String, Object> payload) {
        String callType = payload.getOrDefault("callType", "AUDIO").toString();
        String sdpOffer = extractSdp(payload);
        String convId = payload.getOrDefault("conversationId", "").toString();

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

        CallSession session = result.getCallSession();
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

        String callerName = callerId;
        var callerOpt = userRepository.findById(callerId);
        if (callerOpt.isPresent()) {
            callerName = callerOpt.get().getUsername();
        }

        // Deliver via STOMP socket to receiver
        messaging.convertAndSendToUser(receiverId, "/queue/signal", payload);

        // Deliver INCOMING_CALL payload as well
        Map<String, Object> incomingPayload = new HashMap<>(payload);
        incomingPayload.put("type", "INCOMING_CALL");
        messaging.convertAndSendToUser(receiverId, "/queue/signal", incomingPayload);

        // Send high-priority FCM data push
        var receiverOpt = userRepository.findById(receiverId);
        if (receiverOpt.isPresent() && receiverOpt.get().getFcmToken() != null) {
            String fcmToken = receiverOpt.get().getFcmToken();
            log.info("[Signal] Sending high-priority FCM call push to receiver {} (token={})", receiverId, fcmToken);
            fcmService.sendIncomingCallPush(fcmToken, callerId, callerName, session.getId(), convId, callType, result.isCallWaiting());
        }
    }

    // ── CALL_ANSWER ───────────────────────────────────────────────────────────

    private void handleCallAnswer(String receiverId, String receiverDeviceId, String callerId,
                                   Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        if (!sessionId.isBlank()) {
            AcceptCallResult acceptResult = callPolicyService.acceptPrivateCallAtomic(sessionId, receiverId, receiverDeviceId);
            notifyEndedCalls(acceptResult.getEndedCalls(), receiverId);
            cancelRingingOnOtherDevices(receiverId, receiverDeviceId, sessionId, callerId);
        }

        messaging.convertAndSendToUser(callerId, "/queue/signal", payload);
        if (!sessionId.isBlank()) {
            messaging.convertAndSend("/topic/call/" + sessionId, payload);
        }
    }

    // ── CALL_REJECT ───────────────────────────────────────────────────────────

    private void handleCallReject(String receiverId, String receiverDeviceId, String callerId,
                                   Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        if (!sessionId.isBlank()) {
            callPolicyService.rejectPrivateCall(sessionId, receiverId);
            cancelRingingOnOtherDevices(receiverId, receiverDeviceId, sessionId, callerId);
        }

        messaging.convertAndSendToUser(callerId, "/queue/signal", payload);
    }

    // ── CALL_CANCEL / CALL_HANGUP ─────────────────────────────────────────────

    private void handleCallEnd(String userId, String otherUserId, Map<String, Object> payload) {
        String sessionId = payload.getOrDefault("callSessionId", "").toString();
        if (sessionId.isBlank()) {
            sessionId = payload.getOrDefault("callId", "").toString();
        }

        if (!sessionId.isBlank()) {
            callPolicyService.endPrivateCall(sessionId, userId);
        }

        payload.put("type", "CALL_ENDED");
        messaging.convertAndSendToUser(otherUserId, "/queue/signal", payload);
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
            } else if (approval.getNewGroupCallSession() != null) {
                GroupCallSession newGroup = approval.getNewGroupCallSession();
                Map<String, Object> groupPayload = new HashMap<>();
                groupPayload.put("type", "GROUP_CALL_STARTED");
                groupPayload.put("callSessionId", newGroup.getId());
                groupPayload.put("callId", newGroup.getId());
                groupPayload.put("conversationId", newGroup.getConversationId());
                groupPayload.put("callType", newGroup.getCallType().name());
                broadcastToGroupMembers(newGroup.getConversationId(), userId, groupPayload);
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

        var conv = conversationRepository.findById(conversationId).orElse(null);
        if (conv != null && conv.getMembers() != null) {
            for (var member : conv.getMembers()) {
                if (member.getLeftAt() != null || member.getUser() == null) continue;
                String memberId = member.getUser().getId();
                if (memberId.equals(senderUserId)) continue;
                messaging.convertAndSendToUser(memberId, "/queue/signal", payload);
            }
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

    private void cancelRingingOnOtherDevices(String userId,
                                             String acceptedDeviceId,
                                             String callSessionId,
                                             String peerUserId) {
        if (acceptedDeviceId == null || acceptedDeviceId.isBlank()) return;

        for (String sessionId : presenceService.getActiveSessionIds(userId)) {
            if (acceptedDeviceId.equals(sessionId)) continue;

            SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(sessionId);
            headers.setLeaveMutable(true);
            messaging.convertAndSendToUser(userId, "/queue/signal", Map.of(
                    "type", "CANCEL_RINGING",
                    "callSessionId", callSessionId,
                    "peerUserId", peerUserId,
                    "acceptedByDeviceId", acceptedDeviceId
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
