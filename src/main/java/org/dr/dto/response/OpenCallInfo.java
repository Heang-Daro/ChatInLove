package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OpenCallInfo {
    private String callId;
    private String callType; // "PRIVATE" or "GROUP"
    private CallType mediaType; // AUDIO or VIDEO
    private CallSessionStatus status; // RINGING or ACTIVE
    private String callerId;
    private String callerDeviceId;
    private String receiverId;
    private String receiverDeviceId;
    private String conversationId;
    private String activeDeviceId;
    private boolean isCallWaiting;
    private String existingCallId;
    private LocalDateTime createdAt;

    public static OpenCallInfo fromPrivate(CallSession call, String userId) {
        String activeDeviceId = (userId != null && userId.equals(call.getCallerId()))
                ? call.getCallerDeviceId()
                : call.getReceiverDeviceId();
        return OpenCallInfo.builder()
                .callId(call.getId())
                .callType("PRIVATE")
                .mediaType(call.getCallType())
                .status(call.getStatus())
                .callerId(call.getCallerId())
                .callerDeviceId(call.getCallerDeviceId())
                .receiverId(call.getReceiverId())
                .receiverDeviceId(call.getReceiverDeviceId())
                .activeDeviceId(activeDeviceId)
                .createdAt(call.getCreatedAt())
                .build();
    }

    public static OpenCallInfo fromGroup(GroupCallSession call, String userId) {
        String activeDeviceId = userId != null ? call.getActiveParticipantDeviceIds().get(userId) : null;
        return OpenCallInfo.builder()
                .callId(call.getId())
                .callType("GROUP")
                .mediaType(call.getCallType())
                .status(call.getStatus())
                .callerId(call.getCallerId())
                .callerDeviceId(call.getCallerDeviceId())
                .conversationId(call.getConversationId())
                .activeDeviceId(activeDeviceId)
                .createdAt(call.getCreatedAt())
                .build();
    }
}
