package org.dr.controller;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.dr.dto.integration.GitHubConnectionStatusResponse;
import org.dr.model.User;
import org.dr.service.integration.GitHubIntegrationService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;

/**
 * Authenticated user endpoints for connecting and managing GitHub OAuth integration.
 */
@RestController
@RequestMapping("/api/integrations/github")
@RequiredArgsConstructor
public class GitHubIntegrationController {

    private final GitHubIntegrationService gitHubIntegrationService;

    @GetMapping("/connect")
    public ResponseEntity<Map<String, String>> connect(
            @AuthenticationPrincipal User currentUser,
            @RequestParam(value = "redirect", defaultValue = "false") boolean redirect,
            @RequestParam(value = "redirectAfter", required = false) String redirectAfter,
            HttpServletResponse response) throws IOException {
        String authorizeUrl = gitHubIntegrationService.buildConnectUrl(currentUser, redirectAfter);
        if (redirect) {
            response.sendRedirect(authorizeUrl);
            return null;
        }
        return ResponseEntity.ok(Map.of("authorizeUrl", authorizeUrl));
    }

    @GetMapping("/callback")
    public ResponseEntity<GitHubConnectionStatusResponse> callback(
            @RequestParam("code") String code,
            @RequestParam("state") String state,
            HttpServletResponse response) throws IOException {
        GitHubIntegrationService.CallbackResult result = gitHubIntegrationService.handleOAuthCallback(code, state);
        if (result.redirectUrl() != null && !result.redirectUrl().isBlank()) {
            response.sendRedirect(result.redirectUrl());
            return null;
        }
        return ResponseEntity.ok(result.status());
    }

    @GetMapping("/status")
    public ResponseEntity<GitHubConnectionStatusResponse> status(@AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(gitHubIntegrationService.getStatus(currentUser.getId()));
    }

    @DeleteMapping
    public ResponseEntity<Void> disconnect(@AuthenticationPrincipal User currentUser) {
        gitHubIntegrationService.disconnect(currentUser.getId());
        return ResponseEntity.noContent().build();
    }
}
