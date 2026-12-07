package org.dr.service;

import lombok.RequiredArgsConstructor;
import org.dr.dto.response.SharedProfileResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves public-safe profile previews for deep-link sharing ({@code /u/{shareToken}}).
 */
@Service
@RequiredArgsConstructor
public class SharedProfileService {

    private final UserRepository userRepository;
    private final StorageUrlService storageUrlService;

    @Transactional(readOnly = true)
    public SharedProfileResponse getSharedProfile(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            throw new ResourceNotFoundException("Profile not found");
        }
        String token = shareToken.trim();

        User user = userRepository.findByShareToken(token)
                .or(() -> userRepository.findFirstByUsernameIgnoreCase(token))
                .orElseThrow(() -> new ResourceNotFoundException("Profile not found"));

        return toSharedProfileResponse(user);
    }

    @Transactional
    public SharedProfileResponse regenerateShareToken(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        String newToken = generateUniqueShareToken();
        user.setShareToken(newToken);
        user = userRepository.save(user);
        return toSharedProfileResponse(user);
    }

    private String generateUniqueShareToken() {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = User.generateShareToken();
            if (!userRepository.existsByShareToken(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique share token");
    }

    private SharedProfileResponse toSharedProfileResponse(User user) {
        String resolvedDisplayName = (user.getDisplayName() != null && !user.getDisplayName().isBlank())
                ? user.getDisplayName()
                : user.getUsername();
        String resolvedShareToken = (user.getShareToken() != null && !user.getShareToken().isBlank())
                ? user.getShareToken()
                : user.getUsername();

        return SharedProfileResponse.builder()
                .userId(user.getId())
                .username(user.getUsername())
                .displayName(resolvedDisplayName)
                .avatarUrl(storageUrlService.toAbsoluteUrl(user.getProfileImageUrl()))
                .foregroundUrl(storageUrlService.toAbsoluteUrl(user.getForegroundImageUrl()))
                .bio(user.getBio())
                .shareToken(resolvedShareToken)
                .build();
    }
}
