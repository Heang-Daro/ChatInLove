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
public class InitiateCallResult {
    public enum Outcome {
        CREATED,
        GLARE_MERGED,
        OUTGOING_CALL_BLOCKED,
        TAKEOVER_PENDING
    }

    private Outcome outcome;
    private CallSession callSession;
    private PendingTakeover pendingTakeover;
    private boolean isCallWaiting;
    private String existingCallId;
    private String blockReason;

    /**
     * Calls that were ended automatically because they were stale (the device that held them is
     * no longer connected). The caller of initiatePrivateCall must notify their peers.
     */
    private List<EndedCallNotification> endedCalls;
}