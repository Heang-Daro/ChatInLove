package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.enums.CallEndReason;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EndedCallNotification {
    private String callId;
    private String callType; // "PRIVATE" or "GROUP"
    private String peerUserId; // For private call
    private String conversationId; // For group call
    private CallEndReason reason;
}
