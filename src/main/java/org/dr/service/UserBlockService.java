package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.response.UserBlockResponse;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.User;
import org.dr.model.UserBlock;
import org.dr.repository.UserBlockRepository;
import org.dr.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserBlockService {

    private final UserBlockRepository userBlockRepository;
    private final UserRepository userRepository;

    @Transactional
    public UserBlockResponse blockUser(User blocker, String targetUserId) {
        if (blocker == null) {
            throw new UnauthorizedException("Authentication required");
        }
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("Target user ID is required");
        }
        String blockedId = targetUserId.trim();
        if (blocker.getId().equals(blockedId)) {
            throw new IllegalArgumentException("You cannot block yourself");
        }

        User targetUser = userRepository.findById(blockedId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + blockedId));

        if (userBlockRepository.existsByBlockerIdAndBlockedId(blocker.getId(), blockedId)) {
            throw new DuplicateResourceException("User is already blocked");
        }

        UserBlock block = UserBlock.builder()
                .blocker(blocker)
                .blocked(targetUser)
                .createdAt(Instant.now())
                .build();
        block = userBlockRepository.save(block);

        log.info("[UserBlock] User {} blocked user {}", blocker.getId(), blockedId);
        return toBlockResponse(block);
    }

    @Transactional
    public void unblockUser(User blocker, String targetUserId) {
        if (blocker == null) {
            throw new UnauthorizedException("Authentication required");
        }
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("Target user ID is required");
        }
        String blockedId = targetUserId.trim();

        userBlockRepository.findByBlockerIdAndBlockedId(blocker.getId(), blockedId)
                .ifPresent(userBlockRepository::delete);

        log.info("[UserBlock] User {} unblocked user {}", blocker.getId(), blockedId);
    }

    @Transactional(readOnly = true)
    public List<UserBlockResponse> getBlockedUsers(User blocker) {
        if (blocker == null) {
            throw new UnauthorizedException("Authentication required");
        }
        return userBlockRepository.findByBlockerIdWithBlocked(blocker.getId())
                .stream()
                .map(this::toBlockResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public boolean isBlocked(String user1, String user2) {
        if (user1 == null || user2 == null || user1.isBlank() || user2.isBlank()) {
            return false;
        }
        return userBlockRepository.isBlockRelationBetween(user1.trim(), user2.trim());
    }

    @Transactional(readOnly = true)
    public boolean isBlockedBy(String blockerId, String blockedId) {
        if (blockerId == null || blockedId == null) {
            return false;
        }
        return userBlockRepository.existsByBlockerIdAndBlockedId(blockerId.trim(), blockedId.trim());
    }

    private UserBlockResponse toBlockResponse(UserBlock block) {
        User target = block.getBlocked();
        return UserBlockResponse.builder()
                .id(block.getId())
                .userId(target.getId())
                .username(target.getUsername())
                .displayName(target.getDisplayName())
                .profileImageUrl(target.getProfileImageUrl())
                .blockedAt(block.getCreatedAt())
                .build();
    }
}
