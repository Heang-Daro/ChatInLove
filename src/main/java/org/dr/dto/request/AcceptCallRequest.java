package org.dr.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Data;
import java.util.Map;

@Data
public class AcceptCallRequest {
    private Map<String, Object> sdp;
    @Size(max = 128, message = "deviceId must be at most 128 characters")
    private String deviceId;
}
