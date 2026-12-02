package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingTakeover {
    private String requestId;
    private String userId;
    private String requestingDeviceId;
    private String currentDeviceId;
    private String existingCallId;
    private String existingCallType;
    private String newCallType; // "PRIVATE" or "GROUP"
    private String mediaType; // "AUDIO" or "VIDEO"
    private String targetId; // receiverId for PRIVATE, conversationId for GROUP
    private String sdpOffer;
    private long createdAtMillis;
    private long expiresAtMillis;
}
