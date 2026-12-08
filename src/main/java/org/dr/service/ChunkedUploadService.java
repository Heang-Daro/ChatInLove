package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.InitUploadRequest;
import org.dr.dto.response.UploadInitResponse;
import org.dr.dto.response.UploadResultResponse;
import org.dr.exception.ChecksumMismatchException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.MediaObject;
import org.dr.model.MediaUploadSession;
import org.dr.repository.MediaObjectRepository;
import org.dr.repository.MediaUploadSessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChunkedUploadService {

    private final MediaUploadSessionRepository sessionRepo;
    private final MediaObjectRepository mediaObjectRepo;
    private final MediaAccessService mediaAccessService;
    private final VideoTranscodeService transcodeService;

    @Value("${app.upload.dir:./uploads/}")
    private String completedDirPath;

    @Value("${app.upload.temp-dir:./uploads/temp/}")
    private String tempDirPath;

    @Value("${app.upload.chunk-size:2097152}")
    private long defaultChunkSize;

    // Concurrent offset tracker for atomic multi-chunk updates
    private final Map<String, Long> activeOffsets = new ConcurrentHashMap<>();

    @Transactional
    public UploadInitResponse initSession(String userId, InitUploadRequest req) throws IOException {
        if (userId == null || userId.isBlank() || "anonymous".equals(userId)) {
            throw new UnauthorizedException("Authentication required to initialize media upload");
        }

        boolean encrypted = Boolean.TRUE.equals(req.getIsEncrypted());
        String normalizedExpectedHash = MediaAccessService.normalizeAndValidateSha256(req.getFileHash());
        String verifiedConvId = mediaAccessService.validateUploadConversationAccess(userId, req.getConversationId());

        String uploadId = MediaAccessService.generateOpaqueId();
        Path tempDir = Paths.get(tempDirPath);
        Files.createDirectories(tempDir);

        Path tempFile = tempDir.resolve(uploadId + ".part");
        if (!Files.exists(tempFile)) {
            Files.createFile(tempFile);
        }

        // Security invariant: never persist client original filename or plaintext MIME type when encrypted
        String storedFileName = encrypted
                ? MediaAccessService.generateOpaqueEncryptedFilename(uploadId)
                : sanitizeFileName(req.getFileName());
        String storedContentType = encrypted
                ? MediaAccessService.OCTET_STREAM
                : normalizeLegacyMimeType(req.getMimeType());

        MediaUploadSession session = MediaUploadSession.builder()
                .uploadId(uploadId)
                .uploaderId(userId)
                .conversationId(verifiedConvId)
                .fileName(storedFileName)
                .mimeType(storedContentType)
                .contentType(storedContentType)
                .isEncrypted(encrypted)
                .totalSize(req.getTotalSize())
                .uploadedBytes(0L)
                .expectedSha256(normalizedExpectedHash)
                .status(MediaUploadSession.UploadStatus.UPLOADING)
                .tempFilePath(tempFile.toAbsolutePath().toString())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        sessionRepo.save(session);
        activeOffsets.put(uploadId, 0L);

        return UploadInitResponse.builder()
                .uploadId(uploadId)
                .chunkSize(defaultChunkSize)
                .uploadOffset(0L)
                .build();
    }

    public long getCurrentOffset(String uploadId, String requesterId) {
        MediaUploadSession session = sessionRepo.findById(uploadId).orElse(null);
        if (session == null) {
            return -1L;
        }
        if (requesterId != null && !requesterId.equals(session.getUploaderId())) {
            throw new UnauthorizedException("You do not own this upload session");
        }
        Long cached = activeOffsets.get(uploadId);
        return cached != null ? cached : session.getUploadedBytes();
    }

    public synchronized UploadResultResponse appendChunk(
            String uploadId,
            String requesterId,
            long clientOffset,
            long chunkLength,
            InputStream chunkStream) throws IOException {

        MediaUploadSession session = sessionRepo.findById(uploadId)
                .orElseThrow(() -> new IllegalArgumentException("Upload session not found: " + uploadId));

        if (requesterId != null && !requesterId.equals(session.getUploaderId())) {
            throw new UnauthorizedException("You do not own this upload session");
        }

        if (session.getStatus() == MediaUploadSession.UploadStatus.COMPLETED) {
            return buildCompletedResponse(session);
        }
        if (session.getStatus() == MediaUploadSession.UploadStatus.FAILED) {
            throw new IllegalStateException("Upload session failed; initialize a new upload");
        }

        Long cachedOffset = activeOffsets.get(uploadId);
        long currentServerOffset = cachedOffset != null ? cachedOffset : session.getUploadedBytes();

        // Guard against out-of-order or duplicate chunk transmission
        if (clientOffset != currentServerOffset) {
            log.warn("Offset mismatch for {}: Client sent {}, Server has {}", uploadId, clientOffset, currentServerOffset);
            throw new IllegalStateException("Offset mismatch. Expected: " + currentServerOffset + ", but client sent: " + clientOffset);
        }

        Path targetPath = Paths.get(session.getTempFilePath());

        long newOffset;
        try (RandomAccessFile raf = new RandomAccessFile(targetPath.toFile(), "rw");
             FileChannel fileChannel = raf.getChannel();
             ReadableByteChannel inputChannel = Channels.newChannel(chunkStream)) {

            fileChannel.position(clientOffset);
            ByteBuffer buffer = ByteBuffer.allocateDirect(64 * 1024); // 64KB direct buffer

            long bytesWrittenForChunk = 0;
            while (inputChannel.read(buffer) != -1) {
                buffer.flip();
                bytesWrittenForChunk += fileChannel.write(buffer);
                buffer.clear();
            }

            newOffset = clientOffset + bytesWrittenForChunk;
            if (newOffset > session.getTotalSize()) {
                log.warn("Chunk upload exceeded declared totalSize ({} > {}) for {}",
                        newOffset, session.getTotalSize(), uploadId);
                throw new IllegalArgumentException("Uploaded bytes exceed declared totalSize");
            }

            activeOffsets.put(uploadId, newOffset);
            session.setUploadedBytes(newOffset);
            session.setUpdatedAt(Instant.now());
            sessionRepo.save(session);
        }

        // Close RandomAccessFile/FileChannel BEFORE moving or deleting temp file (required on Windows & clean POSIX semantics)
        if (newOffset >= session.getTotalSize()) {
            return finalizeUpload(session, targetPath);
        }

        return UploadResultResponse.builder()
                .uploadId(uploadId)
                .uploadedBytes(newOffset)
                .totalBytes(session.getTotalSize())
                .completed(false)
                .isEncrypted(session.isEncrypted())
                .build();
    }

    private UploadResultResponse finalizeUpload(MediaUploadSession session, Path tempPath) throws IOException {
        log.info("Finalizing media upload session: {} (encrypted={})", session.getUploadId(), session.isEncrypted());

        long actualSize = Files.size(tempPath);
        String computedHash;
        try (InputStream is = Files.newInputStream(tempPath)) {
            computedHash = MediaAccessService.verifySha256OrThrow(is, session.getExpectedSha256());
        } catch (ChecksumMismatchException e) {
            log.error("Integrity check failed for {}: expected {}, marking session FAILED",
                    session.getUploadId(), session.getExpectedSha256());
            session.setStatus(MediaUploadSession.UploadStatus.FAILED);
            session.setUpdatedAt(Instant.now());
            sessionRepo.save(session);
            activeOffsets.remove(session.getUploadId());
            Files.deleteIfExists(tempPath);
            throw e;
        }

        Path completedDir = Paths.get(completedDirPath);
        Files.createDirectories(completedDir);

        String mediaObjectId = MediaAccessService.generateOpaqueId();
        String finalName = session.isEncrypted()
                ? MediaAccessService.generateOpaqueEncryptedFilename(mediaObjectId)
                : session.getUploadId() + "_" + sanitizeFileName(session.getFileName());
        Path finalPath = completedDir.resolve(finalName);
        Files.move(tempPath, finalPath, StandardCopyOption.REPLACE_EXISTING);

        String effectiveContentType = session.isEncrypted()
                ? MediaAccessService.OCTET_STREAM
                : normalizeLegacyMimeType(session.getContentType());

        MediaObject mediaObject = MediaObject.builder()
                .id(mediaObjectId)
                .uploaderId(session.getUploaderId())
                .conversationId(session.getConversationId())
                .uploadSessionId(session.getUploadId())
                .storageBackend("LOCAL")
                .storageKey(finalPath.toAbsolutePath().toString())
                .isEncrypted(session.isEncrypted())
                .encryptedSizeBytes(session.isEncrypted() ? actualSize : null)
                .encryptedSha256(session.isEncrypted() ? computedHash : null)
                .contentType(effectiveContentType)
                .build();
        mediaObjectRepo.save(mediaObject);

        session.setFinalFilePath(finalPath.toAbsolutePath().toString());
        session.setMediaObjectId(mediaObjectId);
        if (session.isEncrypted()) {
            session.setEncryptedSizeBytes(actualSize);
            session.setEncryptedSha256(computedHash);
            session.setContentType(MediaAccessService.OCTET_STREAM);
            session.setMimeType(MediaAccessService.OCTET_STREAM);
        }
        session.setStatus(MediaUploadSession.UploadStatus.COMPLETED);
        session.setUpdatedAt(Instant.now());
        sessionRepo.save(session);
        activeOffsets.remove(session.getUploadId());

        // CRITICAL: Never invoke FFmpeg / image processors on encrypted ciphertext blobs
        if (!session.isEncrypted()
                && session.getMimeType() != null
                && session.getMimeType().toLowerCase(Locale.ROOT).startsWith("video/")) {
            transcodeService.transcodeToHlsAsync(session.getUploadId(), finalPath);
        }

        return buildCompletedResponse(session);
    }

    private UploadResultResponse buildCompletedResponse(MediaUploadSession session) {
        if (session.isEncrypted()) {
            String objectId = session.getMediaObjectId() != null ? session.getMediaObjectId() : session.getUploadId();
            return UploadResultResponse.builder()
                    .uploadId(session.getUploadId())
                    .uploadedBytes(session.getTotalSize())
                    .totalBytes(session.getTotalSize())
                    .completed(true)
                    .fileUrl(MediaAccessService.MEDIA_FILES_PATH_PREFIX + objectId)
                    .hlsUrl(null)
                    .isEncrypted(true)
                    .build();
        }

        String hlsUrl = (session.getMimeType() != null
                && session.getMimeType().toLowerCase(Locale.ROOT).startsWith("video/"))
                ? "/api/media/hls/" + session.getUploadId() + "/master.m3u8"
                : null;
        return UploadResultResponse.builder()
                .uploadId(session.getUploadId())
                .uploadedBytes(session.getTotalSize())
                .totalBytes(session.getTotalSize())
                .completed(true)
                .fileUrl("/api/media/stream/" + session.getUploadId())
                .hlsUrl(hlsUrl)
                .isEncrypted(false)
                .build();
    }

    private static String normalizeLegacyMimeType(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return MediaAccessService.OCTET_STREAM;
        }
        return mimeType.trim();
    }

    private String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return "file.bin";
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
