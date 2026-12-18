package org.dr.service.integration;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.integration.*;
import org.dr.exception.InvalidCredentialsException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.UserCodeBridge;
import org.dr.repository.UserCodeBridgeRepository;
import org.dr.service.BotService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class CodeBridgeService {

    public static final String BRIDGE_TOKEN_PREFIX = "cil_bridge_";
    public static final String BRIDGE_TOKEN_HEADER = "X-Bridge-Token";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Set<String> ALLOWED_ACTIONS = Set.of(
            "list_dir", "read_file", "write_file", "apply_patch", "git_status", "git_diff"
    );

    private final UserCodeBridgeRepository bridgeRepository;

    private final Map<String, BlockingQueue<QueuedCommand>> commandQueues = new ConcurrentHashMap<>();
    private final Map<String, PendingResult> pendingResults = new ConcurrentHashMap<>();

    @Transactional
    public CodeBridgeInitResponse initPairing(CodeBridgeInitRequest req) {
        String rawToken = BRIDGE_TOKEN_PREFIX + generateRandomToken(24);
        String pairingCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES);

        UserCodeBridge bridge = UserCodeBridge.builder()
                .deviceName(req.deviceName().trim())
                .workspaceName(req.workspaceName().trim())
                .pairingCode(pairingCode)
                .bridgeTokenHash(BotService.hashToken(rawToken))
                .status(UserCodeBridge.BridgeStatus.PENDING_PAIR)
                .pairingExpiresAt(expiresAt)
                .build();
        bridge = bridgeRepository.save(bridge);

        log.info("[CodeBridge] Created pending bridge {} (workspace={})", bridge.getId(), bridge.getWorkspaceName());
        return CodeBridgeInitResponse.builder()
                .bridgeId(bridge.getId())
                .pairingCode(pairingCode)
                .bridgeToken(rawToken)
                .expiresAt(expiresAt)
                .build();
    }

    @Transactional
    public CodeBridgeStatusResponse pairWithUser(String userId, String pairingCode) {
        if (userId == null || userId.isBlank()) {
            throw new UnauthorizedException("Authentication required");
        }
        String code = pairingCode != null ? pairingCode.trim() : "";
        UserCodeBridge bridge = bridgeRepository
                .findFirstByPairingCodeAndStatusOrderByCreatedAtDesc(code, UserCodeBridge.BridgeStatus.PENDING_PAIR)
                .orElseThrow(() -> new ResourceNotFoundException("Invalid or already used pairing code"));

        if (bridge.getPairingExpiresAt().isBefore(Instant.now())) {
            bridge.setStatus(UserCodeBridge.BridgeStatus.REVOKED);
            bridgeRepository.save(bridge);
            throw new IllegalArgumentException("Pairing code has expired; restart the local CLI to get a new code");
        }

        bridge.setUserId(userId);
        bridge.setStatus(UserCodeBridge.BridgeStatus.ACTIVE);
        bridge.setLastSeenAt(Instant.now());
        bridge = bridgeRepository.save(bridge);

        log.info("[CodeBridge] Paired bridge {} to user {} (workspace={})",
                bridge.getId(), userId, bridge.getWorkspaceName());
        return toStatusResponse(bridge);
    }

    @Transactional
    public CodeBridgeStatusResponse pairFromBot(Bot bot, String userId, String pairingCode) {
        assertOfficialBot(bot);
        return pairWithUser(userId, pairingCode);
    }

    @Transactional(readOnly = true)
    public List<CodeBridgeStatusResponse> listUserBridges(String userId) {
        return bridgeRepository.findByUserIdAndStatusOrderByUpdatedAtDesc(userId, UserCodeBridge.BridgeStatus.ACTIVE)
                .stream()
                .map(this::toStatusResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<CodeBridgeStatusResponse> listUserBridgesForBot(Bot bot, String userId) {
        assertOfficialBot(bot);
        return listUserBridges(userId);
    }

    @Transactional
    public void revokeBridge(String userId, String bridgeId) {
        UserCodeBridge bridge = bridgeRepository.findById(bridgeId)
                .orElseThrow(() -> new ResourceNotFoundException("Code bridge not found"));
        if (!userId.equals(bridge.getUserId())) {
            throw new UnauthorizedException("You do not own this code bridge");
        }
        bridge.setStatus(UserCodeBridge.BridgeStatus.REVOKED);
        bridgeRepository.save(bridge);
        commandQueues.remove(bridgeId);
    }

    public List<QueuedCommand> pollForCommands(String rawBridgeToken, long timeoutSeconds) {
        UserCodeBridge bridge = authenticateBridgeToken(rawBridgeToken);
        if (bridge.getStatus() == UserCodeBridge.BridgeStatus.REVOKED) {
            throw new UnauthorizedException("Code bridge has been revoked");
        }
        bridge.setLastSeenAt(Instant.now());
        bridgeRepository.save(bridge);

        BlockingQueue<QueuedCommand> queue = commandQueues.computeIfAbsent(
                bridge.getId(), id -> new LinkedBlockingQueue<>());

        List<QueuedCommand> batch = new ArrayList<>();
        queue.drainTo(batch);
        if (!batch.isEmpty()) {
            return batch;
        }
        long clampedTimeout = Math.max(0, Math.min(20, timeoutSeconds));
        if (clampedTimeout == 0) {
            return List.of();
        }
        try {
            QueuedCommand first = queue.poll(clampedTimeout, TimeUnit.SECONDS);
            if (first != null) {
                batch.add(first);
                queue.drainTo(batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return batch;
    }

    public void submitCommandResult(String rawBridgeToken, String commandId, CodeBridgeCommandResultRequest result) {
        UserCodeBridge bridge = authenticateBridgeToken(rawBridgeToken);
        PendingResult pending = pendingResults.remove(commandId);
        if (pending == null) {
            throw new ResourceNotFoundException("Pending command not found or already timed out: " + commandId);
        }
        if (!bridge.getId().equals(pending.bridgeId())) {
            pendingResults.put(commandId, pending);
            throw new UnauthorizedException("Bridge does not own this command");
        }
        pending.future().complete(result);
    }

    public Map<String, Object> executeBotCommand(Bot bot, String userId, CodeBridgeExecRequest req) {
        assertOfficialBot(bot);
        String action = req.action() != null ? req.action().trim().toLowerCase(Locale.ROOT) : "";
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported code-bridge action: " + req.action());
        }

        List<UserCodeBridge> active = bridgeRepository
                .findByUserIdAndStatusOrderByUpdatedAtDesc(userId, UserCodeBridge.BridgeStatus.ACTIVE);
        if (active.isEmpty()) {
            throw new ResourceNotFoundException("User has no active local code bridge paired");
        }

        UserCodeBridge target;
        if (req.bridgeId() != null && !req.bridgeId().isBlank()) {
            String wantedId = req.bridgeId().trim();
            target = active.stream()
                    .filter(b -> b.getId().equals(wantedId))
                    .findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Active code bridge not found: " + wantedId));
        } else {
            target = active.get(0);
        }

        String commandId = UUID.randomUUID().toString();
        CompletableFuture<CodeBridgeCommandResultRequest> future = new CompletableFuture<>();
        pendingResults.put(commandId, new PendingResult(target.getId(), future));

        QueuedCommand cmd = new QueuedCommand(
                commandId, action, req.path(), req.content(), req.patch(), req.args(), Instant.now());
        commandQueues.computeIfAbsent(target.getId(), id -> new LinkedBlockingQueue<>()).offer(cmd);

        try {
            CodeBridgeCommandResultRequest res = future.get(25, TimeUnit.SECONDS);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("ok", res.ok());
            response.put("bridgeId", target.getId());
            response.put("workspaceName", target.getWorkspaceName());
            response.put("commandId", commandId);
            if (res.output() != null) response.put("output", res.output());
            if (res.error() != null) response.put("error", res.error());
            return response;
        } catch (TimeoutException e) {
            pendingResults.remove(commandId);
            throw new IllegalStateException("Local code bridge did not respond within 25 seconds (is CLI running?)");
        } catch (InterruptedException e) {
            pendingResults.remove(commandId);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for local code bridge");
        } catch (ExecutionException e) {
            pendingResults.remove(commandId);
            throw new IllegalStateException("Code bridge execution failed", e.getCause());
        }
    }

    private UserCodeBridge authenticateBridgeToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new InvalidCredentialsException("Missing X-Bridge-Token header");
        }
        String hash = BotService.hashToken(rawToken.trim());
        return bridgeRepository.findByBridgeTokenHash(hash)
                .orElseThrow(() -> new InvalidCredentialsException("Invalid bridge token"));
    }

    private static void assertOfficialBot(Bot bot) {
        if (bot == null || (!bot.isOfficial() && !bot.isSystem())) {
            throw new UnauthorizedException("Only official app bots can access user code bridges");
        }
    }

    private CodeBridgeStatusResponse toStatusResponse(UserCodeBridge bridge) {
        return CodeBridgeStatusResponse.builder()
                .bridgeId(bridge.getId())
                .deviceName(bridge.getDeviceName())
                .workspaceName(bridge.getWorkspaceName())
                .status(bridge.getStatus().name())
                .lastSeenAt(bridge.getLastSeenAt())
                .createdAt(bridge.getCreatedAt())
                .build();
    }

    private static String generateRandomToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record QueuedCommand(
            String commandId,
            String action,
            String path,
            String content,
            String patch,
            Map<String, Object> args,
            Instant createdAt
    ) {}

    private record PendingResult(String bridgeId, CompletableFuture<CodeBridgeCommandResultRequest> future) {}
}
