package org.dr.dto.integration;

import jakarta.validation.constraints.NotBlank;

import java.util.Map;

public record CodeBridgeExecRequest(
        String bridgeId,
        @NotBlank(message = "action is required") String action,
        String path,
        String content,
        String patch,
        Map<String, Object> args
) {}
