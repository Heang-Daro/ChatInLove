package org.dr.dto.request;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

public record UploadE2eeKeyBundleRequest(
        @NotBlank(message = "identityPublicKey is required")
        String identityPublicKey,
        String signedPreKey,
        String signedPreKeySignature,
        String algorithm,
        List<OneTimePreKeyItem> oneTimePreKeys
) {
    public record OneTimePreKeyItem(
            Integer keyId,
            String publicKey
    ) {}
}
