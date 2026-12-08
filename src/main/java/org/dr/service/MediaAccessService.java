package org.dr.service;

import lombok.RequiredArgsConstructor;
import org.dr.exception.ChecksumMismatchException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Conversation;
import org.dr.model.MediaObject;
import org.dr.model.User;
import org.dr.model.enums.ConversationStatus;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Shared security helper for E2EE media uploads and protected downloads:
 * - Opaque filename & identifier generation
 * - Streaming SHA-256 verification
 * - Conversation membership & object ownership authorization
 */
@Service
@RequiredArgsConstructor
public class MediaAccessService {

    public static final String MEDIA_FILES_PATH_PREFIX = "/api/media/files/";
    public static final String OCTET_STREAM = "application/octet-stream";

    private static final Pattern OPAQUE_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{16,64}$");
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[a-fA-F0-9]{64}$");

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;

    public static String generateOpaqueId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String generateOpaqueEncryptedFilename(String opaqueId) {
        return "enc_" + opaqueId + ".bin";
    }

    public static boolean isValidOpaqueId(String opaqueId) {
        return opaqueId != null && OPAQUE_ID_PATTERN.matcher(opaqueId).matches();
    }

    public static String normalizeAndValidateSha256(String rawHash) {
        if (rawHash == null || rawHash.isBlank()) {
            return null;
        }
        String trimmed = rawHash.trim().toLowerCase(Locale.ROOT);
        if (!SHA256_HEX_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("fileHash must be a valid 64-character SHA-256 hex string");
        }
        return trimmed;
    }

    public static String computeSha256Hex(InputStream in) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                digest.update(buf, 0, r);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    public static String verifySha256OrThrow(InputStream in, String expectedSha256) throws IOException {
        String normalizedExpected = normalizeAndValidateSha256(expectedSha256);
        String actual = computeSha256Hex(in);
        if (normalizedExpected != null && !MessageDigest.isEqual(
                actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                normalizedExpected.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            throw new ChecksumMismatchException("SHA-256 checksum mismatch! Upload corrupted in transit.");
        }
        return actual;
    }

    @Transactional(readOnly = true)
    public String validateUploadConversationAccess(String uploaderId, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        String trimmed = conversationId.trim();
        Conversation conv = conversationRepository.findById(trimmed)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found: " + trimmed));
        if (conv.getStatus() == ConversationStatus.REJECTED) {
            throw new UnauthorizedException("Cannot attach media to a rejected conversation");
        }
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(trimmed, uploaderId)) {
            throw new UnauthorizedException("User is not an active member of conversation " + trimmed);
        }
        return trimmed;
    }

    @Transactional(readOnly = true)
    public boolean canAccessMediaObject(User requester, MediaObject mediaObject) {
        if (requester == null || mediaObject == null) {
            return false;
        }
        String requesterId = requester.getId();
        if (requesterId.equals(mediaObject.getUploaderId())) {
            return true;
        }

        String conversationId = mediaObject.getConversationId();
        if (conversationId != null && !conversationId.isBlank()) {
            Conversation conv = conversationRepository.findById(conversationId).orElse(null);
            if (conv == null || conv.getStatus() == ConversationStatus.REJECTED) {
                return false;
            }
            return conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(
                    conversationId, requesterId);
        }

        // If upload did not pre-declare conversationId (common when encrypted JSON envelope hides mediaUrl),
        // permit access only to peers who share an active non-rejected conversation with the uploader.
        return conversationMemberRepository.existsSharedActiveConversation(
                mediaObject.getUploaderId(), requesterId);
    }
}
