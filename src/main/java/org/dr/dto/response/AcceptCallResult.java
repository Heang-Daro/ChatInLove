package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.CallSession;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AcceptCallResult {
    private CallSession callSession;
    private List<EndedCallNotification> endedCalls;

    /**
     * true only if THIS request moved the call RINGING -> ACTIVE (or it is an idempotent
     * retry from the same device). false means nothing was changed and no other call was ended.
     */
    private boolean accepted;

    /** Set when accepted == false: NOT_FOUND, NOT_RECEIVER, ALREADY_ANSWERED or CALL_NO_LONGER_AVAILABLE. */
    private String rejectReason;
}