package org.dr.service.integration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.integration.GitHubCommitFileRequest;
import org.dr.dto.integration.GitHubConnectionStatusResponse;
import org.dr.dto.integration.GitHubCreatePrRequest;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.UserGitHubConnection;
import org.dr.repository.UserGitHubConnectionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Service
@Slf4j
public class GitHubIntegrationService {

    private static final String GITHUB_AUTH_URL = "https://github.com/login/oauth/authorize";
    private static final String GITHUB_TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String GITHUB_API_BASE = "https://api.github.com";
    private static final Pattern SAFE_GITHUB_SLUG = Pattern.compile("^[a-zA-Z0-9._-]+$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserGitHubConnectionRepository connectionRepository;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    private final Map<String, PendingOAuthState> pendingStates = new ConcurrentHashMap<>();

    @Value("${app.integrations.github.client-id:}")
    private String clientId;

    @Value("${app.integrations.github.client-secret:}")
    private String clientSecret;

    @Value("${app.integrations.github.redirect-uri:}")
    private String redirectUri;

    @Value("${app.integrations.github.frontend-success-url:}")
    private String frontendSuccessUrl;

    @Value("${app.integrations.github.scopes:repo,read:user}")
    private String defaultScopes = "repo,read:user";

    @Autowired
    public GitHubIntegrationService(UserGitHubConnectionRepository connectionRepository,
                                    ObjectMapper objectMapper) {
        this(connectionRepository, RestClient.create(), objectMapper);
    }

    public GitHubIntegrationService(UserGitHubConnectionRepository connectionRepository,
                                    RestClient restClient,
                                    ObjectMapper objectMapper) {
        this.connectionRepository = connectionRepository;
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    public String buildConnectUrl(User user, String redirectAfter) {
        if (user == null) {
            throw new UnauthorizedException("Authentication required");
        }
        assertConfigured();
        pruneExpiredStates();

        String state = generateRandomState();
        pendingStates.put(state, new PendingOAuthState(
                user.getId(),
                sanitizeRedirectAfter(redirectAfter),
                Instant.now().plusSeconds(600)
        ));

        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(GITHUB_AUTH_URL)
                .queryParam("client_id", clientId.trim())
                .queryParam("scope", defaultScopes != null && !defaultScopes.isBlank() ? defaultScopes.trim() : "repo,read:user")
                .queryParam("state", state);
        if (redirectUri != null && !redirectUri.isBlank()) {
            builder.queryParam("redirect_uri", redirectUri.trim());
        }
        return builder.build().encode().toUriString();
    }

    @Transactional
    public CallbackResult handleOAuthCallback(String code, String state) {
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw new IllegalArgumentException("Missing code or state");
        }
        PendingOAuthState pending = pendingStates.remove(state.trim());
        if (pending == null || pending.expiresAt().isBefore(Instant.now())) {
            throw new UnauthorizedException("Invalid or expired GitHub OAuth state");
        }
        assertConfigured();

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId.trim());
        form.add("client_secret", clientSecret.trim());
        form.add("code", code.trim());
        if (redirectUri != null && !redirectUri.isBlank()) {
            form.add("redirect_uri", redirectUri.trim());
        }

        String tokenBody = restClient.post()
                .uri(GITHUB_TOKEN_URL)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(String.class);

        Map<String, Object> tokenMap = readJsonMap(tokenBody);
        String accessToken = stringVal(tokenMap.get("access_token"));
        if (accessToken == null || accessToken.isBlank()) {
            String err = stringVal(tokenMap.get("error_description"));
            throw new UnauthorizedException("GitHub OAuth exchange failed" + (err != null ? ": " + err : ""));
        }
        String scopes = stringVal(tokenMap.get("scope"));

        Map<String, Object> ghUser = fetchGitHubUser(accessToken);
        String githubUsername = stringVal(ghUser.get("login"));
        if (githubUsername == null || githubUsername.isBlank()) {
            throw new IllegalStateException("GitHub user profile missing login");
        }
        Long githubUserId = ghUser.get("id") instanceof Number n ? n.longValue() : null;
        String avatarUrl = stringVal(ghUser.get("avatar_url"));

        UserGitHubConnection conn = connectionRepository.findByUserId(pending.userId())
                .orElseGet(() -> UserGitHubConnection.builder().userId(pending.userId()).build());
        conn.setGithubUserId(githubUserId);
        conn.setGithubUsername(githubUsername);
        conn.setAvatarUrl(avatarUrl);
        conn.setAccessToken(accessToken);
        conn.setScopes(scopes != null ? scopes : defaultScopes);
        conn = connectionRepository.save(conn);

        log.info("[GitHubIntegration] Connected user {} to GitHub @{}", pending.userId(), githubUsername);
        String targetRedirect = pending.redirectAfter() != null ? pending.redirectAfter()
                : (frontendSuccessUrl != null && !frontendSuccessUrl.isBlank() ? frontendSuccessUrl.trim() : null);
        return new CallbackResult(toStatusResponse(conn), targetRedirect);
    }

    @Transactional(readOnly = true)
    public GitHubConnectionStatusResponse getStatus(String userId) {
        return connectionRepository.findByUserId(userId)
                .map(this::toStatusResponse)
                .orElse(GitHubConnectionStatusResponse.builder().connected(false).build());
    }

    @Transactional
    public void disconnect(String userId) {
        connectionRepository.deleteByUserId(userId);
    }

    @Transactional(readOnly = true)
    public GitHubConnectionStatusResponse getBotUserStatus(Bot bot, String userId) {
        assertOfficialBot(bot);
        return getStatus(userId);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listUserRepos(Bot bot, String userId, int page, int perPage) {
        assertOfficialBot(bot);
        String token = requireAccessToken(userId);
        int safePage = Math.max(1, page);
        int safePerPage = Math.min(100, Math.max(1, perPage));

        String uri = UriComponentsBuilder.fromHttpUrl(GITHUB_API_BASE + "/user/repos")
                .queryParam("sort", "updated")
                .queryParam("affiliation", "owner,collaborator,organization_member")
                .queryParam("page", safePage)
                .queryParam("per_page", safePerPage)
                .toUriString();

        String raw = getFromGitHub(uri, token);
        List<Map<String, Object>> repos = readJsonList(raw);
        List<Map<String, Object>> result = new ArrayList<>(repos.size());
        for (Map<String, Object> r : repos) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.get("id"));
            item.put("name", r.get("name"));
            item.put("fullName", r.get("full_name"));
            item.put("private", Boolean.TRUE.equals(r.get("private")));
            item.put("defaultBranch", r.get("default_branch"));
            item.put("htmlUrl", r.get("html_url"));
            item.put("updatedAt", r.get("updated_at"));
            if (r.get("owner") instanceof Map<?, ?> ownerMap) {
                item.put("owner", ownerMap.get("login"));
            }
            result.add(item);
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Object getRepoContents(Bot bot, String userId, String owner, String repo, String path, String ref) {
        assertOfficialBot(bot);
        validateRepoSlug(owner, "owner");
        validateRepoSlug(repo, "repo");
        String token = requireAccessToken(userId);
        String cleanPath = sanitizeRepoPath(path);

        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(
                GITHUB_API_BASE + "/repos/" + owner.trim() + "/" + repo.trim() + "/contents"
                        + (cleanPath.isEmpty() ? "" : "/" + cleanPath));
        if (ref != null && !ref.isBlank()) {
            builder.queryParam("ref", ref.trim());
        }
        String raw = getFromGitHub(builder.build().encode().toUriString(), token);
        Object parsed = readJsonAny(raw);
        if (parsed instanceof Map<?, ?> map && map.get("content") instanceof String b64
                && "base64".equals(map.get("encoding"))) {
            byte[] decoded = Base64.getMimeDecoder().decode(b64);
            Map<String, Object> enriched = new LinkedHashMap<>();
            map.forEach((k, v) -> enriched.put(String.valueOf(k), v));
            enriched.put("decodedContent", new String(decoded, StandardCharsets.UTF_8));
            return enriched;
        }
        return parsed;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> commitRepoFile(Bot bot, String userId, GitHubCommitFileRequest req) {
        assertOfficialBot(bot);
        validateRepoSlug(req.owner(), "owner");
        validateRepoSlug(req.repo(), "repo");
        String cleanPath = sanitizeRepoPath(req.path());
        if (cleanPath.isEmpty()) {
            throw new IllegalArgumentException("path must not be empty");
        }
        String token = requireAccessToken(userId);
        String owner = req.owner().trim();
        String repo = req.repo().trim();

        String targetBranch = (req.branch() != null && !req.branch().isBlank()) ? req.branch().trim() : null;
        if (targetBranch != null && req.baseBranch() != null && !req.baseBranch().isBlank()) {
            ensureBranchExists(token, owner, repo, targetBranch, req.baseBranch().trim());
        }

        String existingSha = findExistingFileSha(token, owner, repo, cleanPath, targetBranch);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", req.message().trim());
        body.put("content", Base64.getEncoder().encodeToString(req.content().getBytes(StandardCharsets.UTF_8)));
        if (existingSha != null) {
            body.put("sha", existingSha);
        }
        if (targetBranch != null) {
            body.put("branch", targetBranch);
        }

        String uri = GITHUB_API_BASE + "/repos/" + owner + "/" + repo + "/contents/" + cleanPath;
        String raw = restClient.put()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        return readJsonMap(raw);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> createPullRequest(Bot bot, String userId, GitHubCreatePrRequest req) {
        assertOfficialBot(bot);
        validateRepoSlug(req.owner(), "owner");
        validateRepoSlug(req.repo(), "repo");
        String token = requireAccessToken(userId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", req.title().trim());
        body.put("head", req.head().trim());
        body.put("base", req.base().trim());
        if (req.body() != null && !req.body().isBlank()) {
            body.put("body", req.body());
        }

        String uri = GITHUB_API_BASE + "/repos/" + req.owner().trim() + "/" + req.repo().trim() + "/pulls";
        String raw = restClient.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        return readJsonMap(raw);
    }

    private void ensureBranchExists(String token, String owner, String repo, String branch, String baseBranch) {
        try {
            getFromGitHub(GITHUB_API_BASE + "/repos/" + owner + "/" + repo + "/git/ref/heads/" + branch, token);
            return;
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() != 404) {
                throw ex;
            }
        }
        String baseRaw = getFromGitHub(
                GITHUB_API_BASE + "/repos/" + owner + "/" + repo + "/git/ref/heads/" + baseBranch, token);
        Map<String, Object> baseRef = readJsonMap(baseRaw);
        Object obj = baseRef.get("object");
        String baseSha = (obj instanceof Map<?, ?> m) ? stringVal(m.get("sha")) : null;
        if (baseSha == null || baseSha.isBlank()) {
            throw new IllegalStateException("Could not resolve baseBranch SHA for " + baseBranch);
        }
        restClient.post()
                .uri(GITHUB_API_BASE + "/repos/" + owner + "/" + repo + "/git/refs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("ref", "refs/heads/" + branch, "sha", baseSha))
                .retrieve()
                .toBodilessEntity();
    }

    private String findExistingFileSha(String token, String owner, String repo, String path, String branch) {
        try {
            UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(
                    GITHUB_API_BASE + "/repos/" + owner + "/" + repo + "/contents/" + path);
            if (branch != null) {
                builder.queryParam("ref", branch);
            }
            String raw = getFromGitHub(builder.build().encode().toUriString(), token);
            Map<String, Object> map = readJsonMap(raw);
            return stringVal(map.get("sha"));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return null;
            }
            throw ex;
        }
    }

    private Map<String, Object> fetchGitHubUser(String accessToken) {
        String raw = getFromGitHub(GITHUB_API_BASE + "/user", accessToken);
        return readJsonMap(raw);
    }

    private String getFromGitHub(String uri, String token) {
        return restClient.get()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .retrieve()
                .body(String.class);
    }

    private String requireAccessToken(String userId) {
        UserGitHubConnection conn = connectionRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User has not connected a GitHub account"));
        if (conn.getAccessToken() == null || conn.getAccessToken().isBlank()) {
            throw new ResourceNotFoundException("GitHub access token is missing");
        }
        return conn.getAccessToken();
    }

    private static void assertOfficialBot(Bot bot) {
        if (bot == null || (!bot.isOfficial() && !bot.isSystem())) {
            throw new UnauthorizedException("Only official app bots can access user GitHub integrations");
        }
    }

    private void assertConfigured() {
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalStateException("GitHub OAuth is not configured on this server (GITHUB_CLIENT_ID / GITHUB_CLIENT_SECRET)");
        }
    }

    private GitHubConnectionStatusResponse toStatusResponse(UserGitHubConnection conn) {
        return GitHubConnectionStatusResponse.builder()
                .connected(true)
                .githubUsername(conn.getGithubUsername())
                .avatarUrl(conn.getAvatarUrl())
                .scopes(conn.getScopes())
                .connectedAt(conn.getConnectedAt())
                .build();
    }

    private static void validateRepoSlug(String value, String fieldName) {
        if (value == null || value.isBlank() || !SAFE_GITHUB_SLUG.matcher(value.trim()).matches()) {
            throw new IllegalArgumentException("Invalid GitHub " + fieldName);
        }
    }

    private static String sanitizeRepoPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String trimmed = rawPath.trim().replace('\\', '/');
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.contains("..")) {
            throw new IllegalArgumentException("Invalid repository path");
        }
        return trimmed;
    }

    private static String sanitizeRedirectAfter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://localhost") || trimmed.startsWith("chatinlove://")) {
            return trimmed;
        }
        return null;
    }

    private static String generateRandomState() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void pruneExpiredStates() {
        Instant now = Instant.now();
        pendingStates.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
    }

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse GitHub JSON response", e);
        }
    }

    private List<Map<String, Object>> readJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse GitHub JSON list response", e);
        }
    }

    private Object readJsonAny(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse GitHub JSON response", e);
        }
    }

    private static String stringVal(Object obj) {
        return obj instanceof String s ? s : null;
    }

    private record PendingOAuthState(String userId, String redirectAfter, Instant expiresAt) {}

    public record CallbackResult(GitHubConnectionStatusResponse status, String redirectUrl) {}
}
