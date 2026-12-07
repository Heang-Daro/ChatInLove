package org.dr.dto.response;

import lombok.Builder;

import java.time.Instant;

@Builder
public record E2eeKeyBundleResponse(
        String userId,
        String identityPublicKey,
        String signedPreKey,
        String signedPreKeySignature,
        String algorithm,
        Integer keyVersion,
        OneTimePreKeyResponse oneTimePreKey,
        Instant updatedAt
) {
    @Builder
    public record OneTimePreKeyResponse(
            Integer keyId,
            String publicKey
    ) {}
}
