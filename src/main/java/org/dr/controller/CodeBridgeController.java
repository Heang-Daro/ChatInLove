package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.integration.*;
import org.dr.model.User;
import org.dr.service.integration.CodeBridgeService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Local Code Bridge endpoints:
 * - {@code /api/code-bridge/**}: called by the user's local CLI using {@code X-Bridge-Token}
 * - {@code /api/integrations/code-bridge/**}: called by authenticated users (JWT) to pair/manage bridges
 */
@RestController
@RequiredArgsConstructor
public class CodeBridgeController {

    private final CodeBridgeService codeBridgeService;

    // ── CLI Endpoints ──────────────────────────────────────────────────────────

    @PostMapping("/api/code-bridge/pair")
    public ResponseEntity<CodeBridgeInitResponse> initPairing(
            @Valid @RequestBody CodeBridgeInitRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(codeBridgeService.initPairing(request));
    }

    @GetMapping("/api/code-bridge/poll")
    public ResponseEntity<Map<String, Object>> pollCommands(
            @RequestHeader(value = CodeBridgeService.BRIDGE_TOKEN_HEADER, required = false) String bridgeToken,
            @RequestParam(value = "timeoutSeconds", defaultValue = "15") long timeoutSeconds) {
        List<CodeBridgeService.QueuedCommand> commands = codeBridgeService.pollForCommands(bridgeToken, timeoutSeconds);
        return ResponseEntity.ok(Map.of("commands", commands));
    }

    @PostMapping("/api/code-bridge/commands/{commandId}/result")
    public ResponseEntity<Map<String, Object>> submitCommandResult(
            @RequestHeader(value = CodeBridgeService.BRIDGE_TOKEN_HEADER, required = false) String bridgeToken,
            @PathVariable String commandId,
            @RequestBody CodeBridgeCommandResultRequest request) {
        codeBridgeService.submitCommandResult(bridgeToken, commandId, request);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    // ── Authenticated User Endpoints ───────────────────────────────────────────

    @PostMapping("/api/integrations/code-bridge/pair")
    public ResponseEntity<CodeBridgeStatusResponse> pairWithUser(
            @AuthenticationPrincipal User currentUser,
            @Valid @RequestBody CodeBridgePairRequest request) {
        return ResponseEntity.ok(codeBridgeService.pairWithUser(currentUser.getId(), request.pairingCode()));
    }

    @GetMapping("/api/integrations/code-bridge")
    public ResponseEntity<List<CodeBridgeStatusResponse>> listMyBridges(
            @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(codeBridgeService.listUserBridges(currentUser.getId()));
    }

    @DeleteMapping("/api/integrations/code-bridge/{bridgeId}")
    public ResponseEntity<Void> revokeBridge(
            @AuthenticationPrincipal User currentUser,
            @PathVariable String bridgeId) {
        codeBridgeService.revokeBridge(currentUser.getId(), bridgeId);
        return ResponseEntity.noContent().build();
    }
}
