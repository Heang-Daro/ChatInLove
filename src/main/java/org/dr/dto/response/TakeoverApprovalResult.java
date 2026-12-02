package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TakeoverApprovalResult {
    private boolean approved;
    private String requestId;
    private String activeCallId;
    private String newCallId;
    private CallSession newPrivateCallSession;
    private GroupCallSession newGroupCallSession;
    private List<EndedCallNotification> endedCalls;
    private String reason;
}
