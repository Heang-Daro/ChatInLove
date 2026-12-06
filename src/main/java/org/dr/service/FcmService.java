package org.dr.service;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.ApnsConfig;
import com.google.firebase.messaging.Aps;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * Firebase Cloud Messaging service for real-time high-priority push notifications.
 * Sends data-only messages (no notification block) with AndroidConfig.Priority.HIGH and ttl = 45s
 * so devices wake up reliably when the app is backgrounded or killed.
 */
@Service
@Slf4j
public class FcmService {

    private static final long CALL_TTL_MILLIS = 45_000L;

    /**
     * Legacy helper kept for backwards compatibility; delegates to the full incoming call push.
     */
    public void sendIncomingCallPush(String fcmToken, String callerId, String callerName,
                                     String callSessionId, String conversationId, String callType, boolean isGroup) {
        sendIncomingCallPush(
                fcmToken,
                isGroup ? "GROUP_CALL_STARTED" : "INCOMING_CALL",
                callerId,
                callerName,
                callSessionId,
                conversationId,
                callType,
                isGroup,
                null,
                null,
                null
        );
    }

    /**
     * Send a data-only, high-priority incoming call push (1-on-1 or group) to a device.
     */
    public void sendIncomingCallPush(String fcmToken,
                                     String type,
                                     String callerId,
                                     String callerName,
                                     String callSessionId,
                                     String conversationId,
                                     String callType,
                                     boolean isGroup,
                                     String groupName,
                                     String sdpJson,
                                     String avatar) {
        if (fcmToken == null || fcmToken.isBlank()) {
            log.debug("[FCM] No token provided for call push — skipping");
            return;
        }

        String resolvedCallType = (callType != null && !callType.isBlank()) ? callType : "AUDIO";
        String resolvedId = callSessionId != null ? callSessionId : "";
        String resolvedCallerId = callerId != null ? callerId : "";

        Map<String, String> data = new HashMap<>();
        data.put("type", (type != null && !type.isBlank()) ? type : (isGroup ? "GROUP_CALL_STARTED" : "INCOMING_CALL"));
        data.put("callId", resolvedId);
        data.put("callSessionId", resolvedId);
        data.put("conversationId", conversationId != null ? conversationId : "");
        data.put("fromUserId", resolvedCallerId);
        data.put("callerUserId", resolvedCallerId);
        data.put("callerName", (callerName != null && !callerName.isBlank()) ? callerName : "Caller");
        data.put("callType", resolvedCallType);
        data.put("isVideo", String.valueOf("VIDEO".equalsIgnoreCase(resolvedCallType)));
        data.put("isGroup", String.valueOf(isGroup));

        if (isGroup && groupName != null && !groupName.isBlank()) {
            data.put("groupName", groupName);
        }
        if (!isGroup && sdpJson != null && !sdpJson.isBlank()) {
            data.put("sdp", sdpJson);
        }
        if (avatar != null && !avatar.isBlank()) {
            data.put("avatar", avatar);
        }

        sendHighPriorityDataPush(fcmToken, data);
    }

    /**
     * Send a data-only, high-priority cancellation push ({@code CANCEL_RINGING} or {@code CALL_ENDED})
     * so an offline/killed callee's CallKit UI dismisses immediately when the caller hangs up.
     */
    public void sendCallCancelPush(String fcmToken,
                                   String type,
                                   String callSessionId,
                                   String conversationId,
                                   String fromUserId,
                                   String reason) {
        if (fcmToken == null || fcmToken.isBlank()) {
            return;
        }

        String resolvedId = callSessionId != null ? callSessionId : "";
        Map<String, String> data = new HashMap<>();
        data.put("type", (type != null && !type.isBlank()) ? type : "CALL_ENDED");
        data.put("callId", resolvedId);
        data.put("callSessionId", resolvedId);
        data.put("conversationId", conversationId != null ? conversationId : "");
        data.put("fromUserId", fromUserId != null ? fromUserId : "");
        data.put("reason", (reason != null && !reason.isBlank()) ? reason : "NORMAL");

        sendHighPriorityDataPush(fcmToken, data);
    }

    /**
     * Sends a data-only payload (no notification block) with HIGH priority and 45s TTL.
     */
    public void sendHighPriorityDataPush(String fcmToken, Map<String, String> data) {
        if (fcmToken == null || fcmToken.isBlank()) return;
        if (FirebaseApp.getApps().isEmpty()) {
            log.debug("[FCM] FirebaseApp is not initialized — skipping push");
            return;
        }

        try {
            Message msg = Message.builder()
                    .setToken(fcmToken)
                    .putAllData(data)
                    .setAndroidConfig(AndroidConfig.builder()
                            .setPriority(AndroidConfig.Priority.HIGH)
                            .setTtl(CALL_TTL_MILLIS)
                            .build())
                    .setApnsConfig(ApnsConfig.builder()
                            .putHeader("apns-priority", "10")
                            .putHeader("apns-push-type", "background")
                            .setAps(Aps.builder()
                                    .setContentAvailable(true)
                                    .build())
                            .build())
                    .build();

            String response = FirebaseMessaging.getInstance().send(msg);
            log.info("[FCM] High-priority data push ({}) sent → messageId={}", data.get("type"), response);
        } catch (FirebaseMessagingException e) {
            log.warn("[FCM] Failed to send push ({}): {}", data.get("type"), e.getMessage());
        }
    }

    public void sendDataPush(String fcmToken, Map<String, String> data) {
        sendHighPriorityDataPush(fcmToken, data);
    }
}
