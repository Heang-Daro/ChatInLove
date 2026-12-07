package org.dr.service;

import lombok.RequiredArgsConstructor;
import org.dr.dto.request.UploadE2eeKeyBundleRequest;
import org.dr.dto.response.E2eeKeyBundleResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.E2eeOneTimePreKey;
import org.dr.model.UserE2eeKey;
import org.dr.repository.E2eeOneTimePreKeyRepository;
import org.dr.repository.UserE2eeKeyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class E2eeKeyService {

    private final UserE2eeKeyRepository keyRepository;
    private final E2eeOneTimePreKeyRepository preKeyRepository;

    @Transactional
    public E2eeKeyBundleResponse uploadMyKeys(String userId, UploadE2eeKeyBundleRequest request) {
        UserE2eeKey entity = keyRepository.findByUserId(userId).orElse(null);
        if (entity == null) {
            entity = UserE2eeKey.builder()
                    .userId(userId)
                    .identityPublicKey(request.identityPublicKey().trim())
                    .signedPreKey(trimOrNull(request.signedPreKey()))
                    .signedPreKeySignature(trimOrNull(request.signedPreKeySignature()))
                    .algorithm(request.algorithm() != null && !request.algorithm().isBlank()
                            ? request.algorithm().trim()
                            : "X25519-AES-GCM")
                    .keyVersion(1)
                    .build();
        } else {
            entity.setIdentityPublicKey(request.identityPublicKey().trim());
            if (request.signedPreKey() != null) {
                entity.setSignedPreKey(trimOrNull(request.signedPreKey()));
            }
            if (request.signedPreKeySignature() != null) {
                entity.setSignedPreKeySignature(trimOrNull(request.signedPreKeySignature()));
            }
            if (request.algorithm() != null && !request.algorithm().isBlank()) {
                entity.setAlgorithm(request.algorithm().trim());
            }
            entity.setKeyVersion((entity.getKeyVersion() == null ? 0 : entity.getKeyVersion()) + 1);
        }

        entity = keyRepository.save(entity);

        if (request.oneTimePreKeys() != null && !request.oneTimePreKeys().isEmpty()) {
            preKeyRepository.deleteByUserId(userId);
            for (var item : request.oneTimePreKeys()) {
                if (item.keyId() != null && item.publicKey() != null && !item.publicKey().isBlank()) {
                    preKeyRepository.save(E2eeOneTimePreKey.builder()
                            .userId(userId)
                            .keyId(item.keyId())
                            .publicKey(item.publicKey().trim())
                            .build());
                }
            }
        }

        return toResponse(entity, null);
    }

    @Transactional
    public E2eeKeyBundleResponse getKeyBundleForUser(String targetUserId) {
        UserE2eeKey entity = keyRepository.findByUserId(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("E2EE key bundle not found for user: " + targetUserId));

        E2eeKeyBundleResponse.OneTimePreKeyResponse consumedPreKey = null;
        var otpkOpt = preKeyRepository.findFirstByUserIdOrderByCreatedAtAsc(targetUserId);
        if (otpkOpt.isPresent()) {
            E2eeOneTimePreKey otpk = otpkOpt.get();
            consumedPreKey = E2eeKeyBundleResponse.OneTimePreKeyResponse.builder()
                    .keyId(otpk.getKeyId())
                    .publicKey(otpk.getPublicKey())
                    .build();
            preKeyRepository.delete(otpk);
        }

        return toResponse(entity, consumedPreKey);
    }

    @Transactional(readOnly = true)
    public List<E2eeKeyBundleResponse> getKeyBundlesBatch(List<String> userIds) {
        if (userIds == null || userIds.isEmpty()) return List.of();
        return keyRepository.findByUserIdIn(userIds).stream()
                .map(k -> toResponse(k, null))
                .toList();
    }

    @Transactional(readOnly = true)
    public long countRemainingPreKeys(String userId) {
        return preKeyRepository.countByUserId(userId);
    }

    private E2eeKeyBundleResponse toResponse(UserE2eeKey entity,
                                             E2eeKeyBundleResponse.OneTimePreKeyResponse otpk) {
        return E2eeKeyBundleResponse.builder()
                .userId(entity.getUserId())
                .identityPublicKey(entity.getIdentityPublicKey())
                .signedPreKey(entity.getSignedPreKey())
                .signedPreKeySignature(entity.getSignedPreKeySignature())
                .algorithm(entity.getAlgorithm())
                .keyVersion(entity.getKeyVersion())
                .oneTimePreKey(otpk)
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private String trimOrNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
