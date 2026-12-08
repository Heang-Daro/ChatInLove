package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.AcceptCallRequest;
import org.dr.dto.response.*;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.User;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.CallPolicyService;
import org.dr.service.FcmService;
import org.dr.service.PresenceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/calls")
@RequiredArgsConstructor
@Slf4j
public class CallController {

    private final CallPolicyService callPolicyService;
    private final CallSessionRepository callSessionRepository;
    private final GroupCallSessionRepository groupCallSessionRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final UserRepository userRepository;
    private final PresenceService presenceService;
    private final FcmService fcmService;
    private final SimpMessagingTemplate messagingTemplate;

    /**
     * Get the active or ringing open call for the authenticated user.
     */
    @GetMapping("/active")
    public ResponseEntity<OpenCallInfo> getActiveCall(@AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return callPolicyService.findUserActiveOrRingingCall(user.getId())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.ok(null));
    }

    /**
     * Acknowledge that the callee's device is ringing (e.g. after waking up via FCM/CallKit).
     * Pushes CALLEE_RINGING to the caller so their UI switches from "Calling..." to "Ringing...".
     */
    @PostMapping("/ringing/{sessionId}")
    public ResponseEntity<Map<String, Object>> acknowledgeRinging(
            @PathVariable String sessionId,
            @RequestBody(required = false) Map<String, String> body,
            @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String calleeId = user.getId();

        CallSession session = callSessionRepository.findById(sessionId).orElse(null);
        if (session == null || !calleeId.equals(session.getReceiverId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        String convId = session.getConversationId();
        if ((convId == null || convId.isBlank()) && body != null) {
            convId = body.get("conversationId");
        }
        String resolvedConvId = convId != null ? convId : "";

        if (session.getStatus() == org.dr.model.enums.CallSessionStatus.RINGING) {
            Map<String, Object> signal = new HashMap<>();
            signal.put("type", "CALLEE_RINGING");
            signal.put("callSessionId", sessionId);
            signal.put("callId", sessionId);
            signal.put("conversationId", resolvedConvId);
            signal.put("fromUserId", calleeId);
            messagingTemplate.convertAndSendToUser(session.getCallerId(), "/queue/signal", signal);
        }

        return ResponseEntity.ok(Map.of(
                "status", session.getStatus().name(),
                "callSessionId", sessionId,
                "conversationId", resolvedConvId
        ));
    }

    /**
     * Accept a call synchronously via HTTP.
     */
    @PostMapping("/accept/{sessionId}")
    public ResponseEntity<Map<String, Object>> acceptCall(@PathVariable String sessionId,
                                                          @Valid @RequestBody(required = false) AcceptCallRequest request,
                                                          @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String calleeId = user.getId();

        CallSession session = callSessionRepository.findById(sessionId).orElse(null);
        if (session == null || !calleeId.equals(session.getReceiverId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        String deviceId = request != null ? request.getDeviceId() : null;
        AcceptCallResult result = callPolicyService.acceptPrivateCallAtomic(sessionId, calleeId, deviceId);

        if (!result.isAccepted()) {
            // Another device answered first, or the call was cancelled / expired.
            // Nothing was changed, so do NOT signal the caller or the other devices.
            Map<String, Object> refused = new HashMap<>();
            refused.put("status", "REJECTED");
            refused.put("callSessionId", sessionId);
            refused.put("reason", result.getRejectReason() != null ? result.getRejectReason() : "FAILED");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(refused);
        }

        notifyEndedCalls(result.getEndedCalls(), calleeId);

        CallSession accepted = result.getCallSession() != null ? result.getCallSession() : session;
        String callerId = accepted.getCallerId();

        cancelRingingOnOtherDevices(calleeId, deviceId, sessionId, callerId);

        Map<String, Object> signal = new HashMap<>();
        signal.put("type", "CALL_ANSWER");
        signal.put("callSessionId", sessionId);
        signal.put("fromUserId", calleeId);
        signal.put("callerUserId", callerId);
        signal.put("status", "ACTIVE");
        if (request != null && request.getSdp() != null) {
            signal.put("sdp", request.getSdp());
        }

        messagingTemplate.convertAndSendToUser(callerId, "/queue/signal", signal);
        messagingTemplate.convertAndSend("/topic/call/" + sessionId, signal);

        Map<String, Object> response = new HashMap<>();
        response.put("status", "SUCCESS");
        response.put("callSessionId", sessionId);
        response.put("callerId", callerId);
        return ResponseEntity.ok(response);
    }

    /**
     * Atomically answer a new call and end the current active call.
     */
    @PostMapping("/{id}/answer-and-end-current")
    public ResponseEntity<Map<String, Object>> answerAndEndCurrent(@PathVariable("id") String sessionId,
                                                                   @Valid @RequestBody(required = false) AcceptCallRequest request,
                                                                   @AuthenticationPrincipal User user) {
        return acceptCall(sessionId, request, user);
    }

    /**
     * Reject a private call via HTTP.
     */
    @PostMapping("/reject/{sessionId}")
    public ResponseEntity<Map<String, Object>> rejectCall(@PathVariable String sessionId,
                                                          @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
                                                          @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String calleeId = user.getId();

        CallSession session = callSessionRepository.findById(sessionId).orElse(null);
        if (session == null || !calleeId.equals(session.getReceiverId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        Optional<CallSession> rejected = callPolicyService.rejectPrivateCallIfRinging(sessionId, calleeId);
        if (rejected.isEmpty()) {
            // Already answered / ended: a late reject must not tell the caller "rejected".
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("status", "NOT_RINGING", "callSessionId", sessionId));
        }
        cancelRingingOnOtherDevices(calleeId, deviceId, sessionId, session.getCallerId());

        Map<String, Object> signal = new HashMap<>();
        signal.put("type", "CALL_REJECT");
        signal.put("callSessionId", sessionId);
        signal.put("fromUserId", calleeId);

        messagingTemplate.convertAndSendToUser(session.getCallerId(), "/queue/signal", signal);
        messagingTemplate.convertAndSend("/topic/call/" + sessionId, signal);

        return ResponseEntity.ok(Map.of("status", "REJECTED"));
    }

    /**
     * Hang up a call via HTTP.
     */
    @PostMapping("/hangup/{sessionId}")
    public ResponseEntity<Map<String, Object>> hangupCall(@PathVariable String sessionId,
                                                          @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
                                                          @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return endCall(sessionId, user);
    }

    /**
     * End a call (private or group) via HTTP.
     */
    @PostMapping("/{id}/end")
    public ResponseEntity<Map<String, Object>> endCall(@PathVariable("id") String callId,
                                                       @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String userId = user.getId();

        Optional<CallSession> privateOpt = callSessionRepository.findById(callId);
        if (privateOpt.isPresent()) {
            CallSession s = privateOpt.get();
            if (!userId.equals(s.getCallerId()) && !userId.equals(s.getReceiverId())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            Optional<CallSession> ended = callPolicyService.endPrivateCallIfOpen(callId, userId);
            if (ended.isEmpty()) {
                // Already closed (hang-up from the other side, sweeper, ...): idempotent success,
                // no duplicate CALL_ENDED.
                return ResponseEntity.ok(Map.of("status", "ENDED"));
            }
            String targetId = s.getCallerId().equals(userId) ? s.getReceiverId() : s.getCallerId();

            Map<String, Object> signal = Map.of(
                    "type", "CALL_ENDED",
                    "callId", callId,
                    "callSessionId", callId,
                    "callType", "PRIVATE",
                    "reason", "NORMAL",
                    "fromUserId", userId
            );

            if (targetId != null) {
                messagingTemplate.convertAndSendToUser(targetId, "/queue/signal", signal);
                if (!presenceService.isOnline(targetId)) {
                    String cancelType = ended.get().getAnsweredAt() == null
                            ? "CALL_CANCELLED"
                            : "CALL_ENDED";
                    fcmService.sendCallCancelToUser(targetId, cancelType, callId, "", userId, "NORMAL");
                }
            }
            messagingTemplate.convertAndSend("/topic/call/" + callId, signal);
            return ResponseEntity.ok(Map.of("status", "ENDED"));
        }

        Optional<GroupCallSession> groupOpt = groupCallSessionRepository.findById(callId);
        if (groupOpt.isPresent()) {
            GroupCallSession g = groupOpt.get();
            if (conversationMemberRepository.findByConversationIdAndUserId(g.getConversationId(), userId).isEmpty()) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }

            callPolicyService.leaveGroupCall(callId, userId, null);
            Map<String, Object> signal = Map.of(
                    "type", "CALL_ENDED",
                    "callId", callId,
                    "callType", "GROUP",
                    "reason", "NORMAL",
                    "fromUserId", userId
            );
            messagingTemplate.convertAndSend("/topic/conversations/" + g.getConversationId() + "/call", signal);
            return ResponseEntity.ok(Map.of("status", "ENDED"));
        }

        return ResponseEntity.notFound().build();
    }

    /**
     * Atomically join a group call and end the user's current active call.
     */
    @PostMapping("/groups/calls/{id}/join-and-end-current")
    public ResponseEntity<Map<String, Object>> joinGroupAndEndCurrent(@PathVariable("id") String sessionId,
                                                                      @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
                                                                      @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String userId = user.getId();

        GroupCallSession session = groupCallSessionRepository.findById(sessionId).orElse(null);
        if (session == null || conversationMemberRepository.findByConversationIdAndUserId(session.getConversationId(), userId).isEmpty()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        JoinGroupCallResult result = callPolicyService.joinGroupCallAtomic(sessionId, userId, deviceId);
        notifyEndedCalls(result.getEndedCalls(), userId);

        Map<String, Object> signal = Map.of(
                "type", "JOIN_CALL",
                "callSessionId", sessionId,
                "conversationId", session.getConversationId(),
                "fromUserId", userId,
                "activeParticipants", result.getGroupCallSession() != null ? result.getGroupCallSession().getActiveParticipantIds() : List.of()
        );
        messagingTemplate.convertAndSend("/topic/conversations/" + session.getConversationId() + "/call", signal);

        return ResponseEntity.ok(Map.of("status", "JOINED", "callSessionId", sessionId));
    }

    /**
     * Approve a multi-device takeover request.
     */
    @PostMapping("/takeover/{requestId}/approve")
    public ResponseEntity<Map<String, Object>> approveTakeover(@PathVariable String requestId,
                                                               @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
                                                               @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        TakeoverApprovalResult result = callPolicyService.approveTakeover(requestId, user.getId(), deviceId);
        if (!result.isApproved()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("status", "DENIED", "reason", result.getReason()));
        }

        notifyEndedCalls(result.getEndedCalls(), user.getId());
        return ResponseEntity.ok(Map.of("status", "APPROVED", "newCallId", result.getNewCallId() != null ? result.getNewCallId() : ""));
    }

    /**
     * Deny a multi-device takeover request.
     */
    @PostMapping("/takeover/{requestId}/deny")
    public ResponseEntity<Map<String, Object>> denyTakeover(@PathVariable String requestId,
                                                            @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
                                                            @AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        TakeoverApprovalResult result = callPolicyService.denyTakeover(requestId, user.getId(), deviceId);
        return ResponseEntity.ok(Map.of("status", "DENIED", "requestId", requestId));
    }

    @GetMapping("/session/{sessionId}")
    public ResponseEntity<Object> getCallSession(@PathVariable String sessionId) {
        Optional<CallSession> privateOpt = callSessionRepository.findById(sessionId);
        if (privateOpt.isPresent()) return ResponseEntity.ok(privateOpt.get());

        Optional<GroupCallSession> groupOpt = groupCallSessionRepository.findById(sessionId);
        if (groupOpt.isPresent()) return ResponseEntity.ok(groupOpt.get());

        return ResponseEntity.notFound().build();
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
                messagingTemplate.convertAndSendToUser(n.getPeerUserId(), "/queue/signal", signal);
            } else if ("GROUP".equalsIgnoreCase(n.getCallType()) && n.getConversationId() != null) {
                messagingTemplate.convertAndSend("/topic/conversations/" + n.getConversationId() + "/call", signal);
            }
        }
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
            messagingTemplate.convertAndSendToUser(userId, "/queue/signal", Map.of(
                    "type", "CANCEL_RINGING",
                    "callSessionId", callSessionId,
                    "peerUserId", peerUserId,
                    "acceptedByDeviceId", acceptedDeviceId
            ), headers.getMessageHeaders());
        }
    }
}