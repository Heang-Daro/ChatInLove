package org.dr.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.dr.model.GroupCallSession;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JoinGroupCallResult {
    private GroupCallSession groupCallSession;
    private List<EndedCallNotification> endedCalls;
}
