package org.dr.dto.integration;

public record CodeBridgeCommandResultRequest(
        boolean ok,
        Object output,
        String error
) {}
