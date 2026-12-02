package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.GroupCallSession;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InitiateGroupCallResult {
    public enum Outcome {
        CREATED,
        REUSED,
        OUTGOING_CALL_BLOCKED,
        TAKEOVER_PENDING
    }

    private Outcome outcome;
    private GroupCallSession groupCallSession;
    private PendingTakeover pendingTakeover;
    private String blockReason;
}
