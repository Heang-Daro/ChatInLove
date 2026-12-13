package org.dr.ws.signal;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.UserRepository;
import org.dr.service.FcmService;
import org.dr.service.PresenceService;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Coordinates high-priority FCM push notifications for offline call recipients (SRP).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CallPushNotificationService {

    private final FcmService fcmService;
    private final SimpMessagingTemplate messaging;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final UserRepository userRepository;
    private final PresenceService presenceService;

    public void sendPrivateCallPush(String receiverId,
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

    public void sendGroupCallPush(String conversationId,
                                  String callerId,
                                  String callSessionId,
                                  String callType) {
        var conv = conversationRepository.findById(conversationId).orElse(null);
        if (conv == null) return;

        var callerOpt = userRepository.findById(callerId);
        String callerName = callerOpt.map(User::getUsername).orElse(callerId);
        String callerAvatar = callerOpt.map(User::getProfileImageUrl).orElse(null);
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
}
