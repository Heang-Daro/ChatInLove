package org.dr.service;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.AndroidNotification;
import com.google.firebase.messaging.ApnsConfig;
import com.google.firebase.messaging.Aps;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.enums.MessageType;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Firebase Cloud Messaging service for real-time high-priority push notifications.
 * Sends data-only messages (no notification block) for calls and high-priority message pushes
 * on channel {@code chat_messages_channel} across all active device tokens for a user.
 */
@Service
@Slf4j
public class FcmService {

    private static final long CALL_TTL_MILLIS = 45_000L;
    private static final int MAX_FCM_DATA_BYTES = 3800;
    private static final int MAX_FCM_MESSAGE_PAYLOAD_BYTES = 3500;
    private static final String CHAT_MESSAGES_CHANNEL = "chat_messages_channel";

    @Autowired(required = false)
    private DeviceSessionRepository deviceSessionRepository;

    @Autowired(required = false)
    private UserRepository userRepository;

    public List<String> resolveFcmTokensForUserExcludingSession(String userId, String excludedSessionId) {
        if (excludedSessionId == null || excludedSessionId.isBlank()) {
            return resolveFcmTokensForUser(userId);
        }
        if (deviceSessionRepository == null) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(
                deviceSessionRepository.findActiveFcmTokensByUserIdExcludingSession(
                        userId, excludedSessionId, Instant.now())));
    }

    public List<String> resolveFcmTokensForUser(String userId) {
        if (userId == null || userId.isBlank()) return List.of();
        Set<String> tokens = new LinkedHashSet<>();

        if (deviceSessionRepository != null) {
            try {
                tokens.addAll(deviceSessionRepository.findActiveFcmTokensByUserId(userId, Instant.now()));
            } catch (Exception e) {
                log.debug("[FCM] Could not query device_sessions tokens for user={}: {}", userId, e.getMessage());
            }
        }
        if (userRepository != null) {
            userRepository.findById(userId).ifPresent(u -> {
                if (u.getFcmToken() != null && !u.getFcmToken().isBlank()) {
                    tokens.add(u.getFcmToken().trim());
                }
            });
        }
        return new ArrayList<>(tokens);
    }

    /**
     * Send a data-only high-priority incoming call push to all active tokens of {@code targetUserId}.
     *
     * @return {@code true} if at least one FCM message was accepted by Firebase
     */
    public boolean sendIncomingCallToUser(String targetUserId,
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
        List<String> tokens = resolveFcmTokensForUser(targetUserId);
        log.info("[FCM] Preparing {} push for user={} (tokens={})", type, targetUserId, tokens.size());
        if (tokens.isEmpty()) {
            log.info("[FCM] Skipping {} push for user={} (0 registered tokens)", type, targetUserId);
            return false;
        }
        boolean anySent = false;
        for (String token : tokens) {
            if (sendIncomingCallPush(token, type, callerId, callerName, callSessionId,
                    conversationId, callType, isGroup, groupName, sdpJson, avatar)) {
                anySent = true;
            }
        }
        return anySent;
    }

    /**
     * Send a data-only high-priority cancellation push ({@code CALL_CANCELLED} or {@code CALL_ENDED})
     * to all active tokens of {@code targetUserId}.
     */
    public void sendCallCancelToUser(String targetUserId,
                                     String type,
                                     String callSessionId,
                                     String conversationId,
                                     String fromUserId,
                                     String reason) {
        List<String> tokens = resolveFcmTokensForUser(targetUserId);
        log.info("[FCM] Preparing {} push for user={} (tokens={})", type, targetUserId, tokens.size());
        if (tokens.isEmpty()) {
            log.info("[FCM] Skipping {} push for user={} (0 registered tokens)", type, targetUserId);
            return;
        }
        for (String token : tokens) {
            sendCallCancelPush(token, type, callSessionId, conversationId, fromUserId, reason);
        }
    }

    /**
     * Send a HIGH-priority NEW_MESSAGE FCM push to all active tokens of {@code recipientUserId}.
     */
    public void sendNewMessageToUser(String recipientUserId,
                                     String conversationId,
                                     String messageId,
                                     String senderId,
                                     String senderName,
                                     String chatName,
                                     boolean isEncrypted,
                                     String content) {
        sendNewMessageToUser(
                recipientUserId, conversationId, messageId, senderId,
                senderName, chatName, isEncrypted, MessageType.TEXT, content
        );
    }

    /**
     * Send a HIGH-priority NEW_MESSAGE FCM push with redacted encrypted previews by message type.
     */
    public void sendNewMessageToUser(String recipientUserId,
                                     String conversationId,
                                     String messageId,
                                     String senderId,
                                     String senderName,
                                     String chatName,
                                     boolean isEncrypted,
                                     MessageType messageType,
                                     String content) {
        sendNewMessageToUserExcludingSession(
                recipientUserId, conversationId, messageId, senderId, senderName,
                chatName, isEncrypted, messageType, content, null);
    }

    /**
     * Send a HIGH-priority NEW_MESSAGE FCM push, optionally excluding a specific DeviceSession
     * (e.g., so a login notification is sent to existing devices but never to the newly logged-in device).
     */
    public void sendNewMessageToUserExcludingSession(String recipientUserId,
                                                     String conversationId,
                                                     String messageId,
                                                     String senderId,
                                                     String senderName,
                                                     String chatName,
                                                     boolean isEncrypted,
                                                     MessageType messageType,
                                                     String content,
                                                     String excludedSessionId) {
        sendChatNotificationExcludingSession(
                recipientUserId, conversationId, messageId, senderId, senderName,
                chatName, isEncrypted, messageType, content, excludedSessionId, false);
    }

    /**
     * Send a HIGH-priority MENTION FCM push when a user is @mentioned in a group conversation.
     */
    public void sendMentionToUserExcludingSession(String recipientUserId,
                                                  String conversationId,
                                                  String messageId,
                                                  String senderId,
                                                  String senderName,
                                                  String chatName,
                                                  boolean isEncrypted,
                                                  MessageType messageType,
                                                  String content,
                                                  String excludedSessionId) {
        sendChatNotificationExcludingSession(
                recipientUserId, conversationId, messageId, senderId, senderName,
                chatName, isEncrypted, messageType, content, excludedSessionId, true);
    }

    private void sendChatNotificationExcludingSession(String recipientUserId,
                                                      String conversationId,
                                                      String messageId,
                                                      String senderId,
                                                      String senderName,
                                                      String chatName,
                                                      boolean isEncrypted,
                                                      MessageType messageType,
                                                      String content,
                                                      String excludedSessionId,
                                                      boolean isMention) {
        String eventType = isMention ? "MENTION" : "NEW_MESSAGE";
        List<String> tokens = (excludedSessionId != null && !excludedSessionId.isBlank())
                ? resolveFcmTokensForUserExcludingSession(recipientUserId, excludedSessionId)
                : resolveFcmTokensForUser(recipientUserId);
        log.info("[FCM] Preparing {} push for user={} conv={} (tokens={})",
                eventType, recipientUserId, conversationId, tokens.size());
        if (tokens.isEmpty()) {
            log.info("[FCM] Skipping {} push for user={} (0 registered tokens)", eventType, recipientUserId);
            return;
        }

        // Security invariant: never expose E2EE JSON envelope/ciphertext inside push notifications
        String safeSender = truncateUtf8(
                (senderName != null && !senderName.isBlank()) ? senderName : "Someone", 64);
        String safeChat = truncateUtf8(
                (chatName != null && !chatName.isBlank()) ? chatName : safeSender, 80);

        String rawPreview = isEncrypted
                ? (isMention ? safeSender + " mentioned you" : buildEncryptedNotificationPreview(messageType))
                : buildMessagePreview(content);

        String title;
        if (isMention) {
            title = truncateUtf8(
                    (chatName != null && !chatName.isBlank() && !chatName.equals(senderName))
                            ? safeSender + " mentioned you in " + safeChat
                            : safeSender + " mentioned you",
                    110);
        } else {
            title = truncateUtf8(
                    (chatName != null && !chatName.isBlank() && !chatName.equals(senderName))
                            ? safeSender + " in " + safeChat
                            : ((senderName != null && !senderName.isBlank()) ? safeSender : "New message"),
                    110);
        }

        Map<String, String> data = new HashMap<>();
        data.put("type", eventType);
        data.put("isMention", String.valueOf(isMention));
        data.put("messageType", messageType != null ? messageType.name() : MessageType.TEXT.name());
        data.put("conversationId", conversationId != null ? conversationId : "");
        data.put("messageId", messageId != null ? messageId : "");
        data.put("senderId", senderId != null ? senderId : "");
        data.put("senderName", safeSender);
        data.put("chatName", safeChat);
        data.put("isEncrypted", String.valueOf(isEncrypted));

        // Reserve room for notification title+body plus fixed data keys so FCM never exceeds its 4 KB payload cap
        int overheadBytes = estimateDataBytes(data)
                + title.getBytes(StandardCharsets.UTF_8).length
                + 16; // "body" + "preview" keys
        int maxPreviewBytes = Math.max(48, (MAX_FCM_MESSAGE_PAYLOAD_BYTES - overheadBytes) / 2);
        String preview = truncateUtf8(rawPreview, maxPreviewBytes);
        data.put("body", preview);
        data.put("preview", preview);

        for (String token : tokens) {
            sendChatMessagePush(token, title, preview, data);
        }
    }

    private static String buildEncryptedNotificationPreview(MessageType messageType) {
        if (messageType == MessageType.IMAGE) {
            return "\uD83D\uDD12 New encrypted photo";
        }
        if (messageType == MessageType.VIDEO) {
            return "\uD83D\uDD12 New encrypted video";
        }
        return "\uD83D\uDD12 New encrypted message";
    }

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
    public boolean sendIncomingCallPush(String fcmToken,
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
            return false;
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
        if (avatar != null && !avatar.isBlank()) {
            data.put("avatar", avatar);
        }
        if (!isGroup && sdpJson != null && !sdpJson.isBlank()) {
            int baseBytes = estimateDataBytes(data);
            int sdpBytes = 3 + sdpJson.getBytes(StandardCharsets.UTF_8).length;
            if (baseBytes + sdpBytes <= MAX_FCM_DATA_BYTES) {
                data.put("sdp", sdpJson);
            } else {
                log.info("[FCM] Omitting sdp from FCM payload ({} bytes > {} limit); callee will receive SDP on STOMP reconnect",
                        baseBytes + sdpBytes, MAX_FCM_DATA_BYTES);
            }
        }

        return sendHighPriorityDataPush(fcmToken, data);
    }

    /**
     * Send a data-only, high-priority cancellation push ({@code CALL_CANCELLED}, {@code CANCEL_RINGING}, or {@code CALL_ENDED})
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
    public boolean sendHighPriorityDataPush(String fcmToken, Map<String, String> data) {
        if (fcmToken == null || fcmToken.isBlank()) return false;
        if (FirebaseApp.getApps().isEmpty()) {
            log.warn("[FCM] FirebaseApp is NOT initialized — dropping {} push (token={})",
                    data.get("type"), maskToken(fcmToken));
            return false;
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
            log.info("[FCM] High-priority data push ({}) sent to token={} → messageId={}",
                    data.get("type"), maskToken(fcmToken), response);
            return true;
        } catch (FirebaseMessagingException e) {
            log.error("[FCM] Failed high-priority data push ({}) to token={}: errorCode={} message={}",
                    data.get("type"), maskToken(fcmToken), e.getMessagingErrorCode(), e.getMessage());
            return false;
        }
    }

    protected void sendChatMessagePush(String fcmToken, String title, String body, Map<String, String> data) {
        if (fcmToken == null || fcmToken.isBlank()) return;
        if (FirebaseApp.getApps().isEmpty()) {
            log.warn("[FCM] FirebaseApp is NOT initialized — dropping NEW_MESSAGE push (token={})",
                    maskToken(fcmToken));
            return;
        }

        try {
            Message msg = Message.builder()
                    .setToken(fcmToken)
                    .setNotification(Notification.builder()
                            .setTitle(title)
                            .setBody(body)
                            .build())
                    .putAllData(data)
                    .setAndroidConfig(AndroidConfig.builder()
                            .setPriority(AndroidConfig.Priority.HIGH)
                            .setNotification(AndroidNotification.builder()
                                    .setChannelId(CHAT_MESSAGES_CHANNEL)
                                    .build())
                            .build())
                    .setApnsConfig(ApnsConfig.builder()
                            .putHeader("apns-priority", "10")
                            .setAps(Aps.builder()
                                    .setSound("default")
                                    .build())
                            .build())
                    .build();

            String response = FirebaseMessaging.getInstance().send(msg);
            log.info("[FCM] NEW_MESSAGE push sent to token={} → messageId={}",
                    maskToken(fcmToken), response);
        } catch (FirebaseMessagingException e) {
            log.error("[FCM] Failed NEW_MESSAGE push to token={}: errorCode={} message={}",
                    maskToken(fcmToken), e.getMessagingErrorCode(), e.getMessage());
        }
    }

    public void sendDataPush(String fcmToken, Map<String, String> data) {
        sendHighPriorityDataPush(fcmToken, data);
    }

    private int estimateDataBytes(Map<String, String> data) {
        int total = 0;
        for (Map.Entry<String, String> e : data.entrySet()) {
            total += e.getKey().getBytes(StandardCharsets.UTF_8).length;
            if (e.getValue() != null) {
                total += e.getValue().getBytes(StandardCharsets.UTF_8).length;
            }
        }
        return total;
    }

    private String buildMessagePreview(String content) {
        if (content == null || content.isBlank()) return "Sent a message";
        String trimmed = content.trim();
        return trimmed.length() > 180 ? trimmed.substring(0, 177) + "..." : trimmed;
    }

    private static String truncateUtf8(String value, int maxBytes) {
        if (value == null || maxBytes <= 0) return "";
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= maxBytes) return value;

        int end = 0;
        int bytes = 0;
        while (end < value.length()) {
            int cp = value.codePointAt(end);
            int charCount = Character.charCount(cp);
            int cpBytes = value.substring(end, end + charCount).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + cpBytes > maxBytes) {
                break;
            }
            bytes += cpBytes;
            end += charCount;
        }
        return value.substring(0, end);
    }

    private String maskToken(String token) {
        if (token == null || token.length() <= 12) return "***";
        return token.substring(0, 8) + "..." + token.substring(token.length() - 4);
    }
}
