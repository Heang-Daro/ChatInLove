package org.dr.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.dr.exception.UnauthorizedException;
import org.dr.model.MediaObject;
import org.dr.model.enums.MessageType;
import org.dr.repository.MediaObjectRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.UUID;

@Service
@Slf4j
public class FileService {

    private final StorageUrlService storageUrlService;
    private final MediaObjectRepository mediaObjectRepository;
    private final MediaAccessService mediaAccessService;

    @Value("${supabase.url:}")
    private String supabaseUrl;

    @Value("${supabase.service-role-key:}")
    private String serviceRoleKey;

    @Value("${supabase.bucket.name:}")
    private String bucketName;

    @Value("${app.upload.dir:./uploads/}")
    private String localUploadDir = "./uploads/";

    private final RestClient restClient = RestClient.create();

    @Autowired
    public FileService(StorageUrlService storageUrlService,
                       MediaObjectRepository mediaObjectRepository,
                       MediaAccessService mediaAccessService) {
        this.storageUrlService = storageUrlService;
        this.mediaObjectRepository = mediaObjectRepository;
        this.mediaAccessService = mediaAccessService;
    }

    /** Backwards-compatible constructor for isolated unit tests. */
    public FileService(StorageUrlService storageUrlService) {
        this(storageUrlService, null, null);
    }

    private String getCleanKey() {
        if (serviceRoleKey == null) return "";
        String key = serviceRoleKey.trim();
        if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
            key = key.substring(1, key.length() - 1).trim();
        }
        if (key.toLowerCase(Locale.ROOT).startsWith("bearer ")) key = key.substring(7).trim();
        return key;
    }

    public UploadResult upload(MultipartFile file) throws IOException {
        return upload(file, null, false, null, null);
    }

    public UploadResult upload(MultipartFile file,
                               String uploaderId,
                               boolean isEncrypted,
                               String fileHash,
                               String conversationId) throws IOException {
        if (isEncrypted) {
            return uploadEncryptedBlob(file, uploaderId, fileHash, conversationId);
        }
        return uploadToStorage(file, determineMessageType(file.getContentType(), file.getOriginalFilename()));
    }

    /** Upload only a validated unencrypted image; profile media are capped at 5 MB. */
    public UploadResult uploadImage(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) throw new IOException("Image file is empty");
        if (file.getSize() > 5L * 1024 * 1024) throw new IOException("Image must be 5 MB or smaller");
        String contentType = file.getContentType();
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            throw new IOException("Only image files are allowed");
        }
        return uploadToStorage(file, MessageType.IMAGE);
    }

    private UploadResult uploadEncryptedBlob(MultipartFile file,
                                             String uploaderId,
                                             String fileHash,
                                             String conversationId) throws IOException {
        if (uploaderId == null || uploaderId.isBlank()) {
            throw new UnauthorizedException("Authentication required for encrypted media upload");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Encrypted media file must not be empty");
        }
        if (mediaAccessService != null && conversationId != null && !conversationId.isBlank()) {
            conversationId = mediaAccessService.validateUploadConversationAccess(uploaderId, conversationId);
        }

        // Bypass media parsing/resizing/EXIF completely; verify SHA-256 against optional fileHash
        String sha256Hex;
        try (InputStream in = file.getInputStream()) {
            sha256Hex = MediaAccessService.verifySha256OrThrow(in, fileHash);
        }

        String mediaObjectId = MediaAccessService.generateOpaqueId();
        String opaqueFileName = MediaAccessService.generateOpaqueEncryptedFilename(mediaObjectId);
        long sizeBytes = file.getSize();

        String storageBackend;
        String storageKey;

        if (isRealSupabaseConfigured()) {
            uploadBytesToSupabase(opaqueFileName, file.getBytes(), MediaAccessService.OCTET_STREAM);
            storageBackend = "SUPABASE";
            storageKey = opaqueFileName;
        } else {
            Path dir = Paths.get(localUploadDir != null && !localUploadDir.isBlank() ? localUploadDir : "./uploads/");
            Files.createDirectories(dir);
            Path target = dir.resolve(opaqueFileName);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            storageBackend = "LOCAL";
            storageKey = target.toAbsolutePath().toString();
        }

        if (mediaObjectRepository != null) {
            MediaObject mediaObject = MediaObject.builder()
                    .id(mediaObjectId)
                    .uploaderId(uploaderId)
                    .conversationId(conversationId)
                    .storageBackend(storageBackend)
                    .storageKey(storageKey)
                    .isEncrypted(true)
                    .encryptedSizeBytes(sizeBytes)
                    .encryptedSha256(sha256Hex)
                    .contentType(MediaAccessService.OCTET_STREAM)
                    .build();
            mediaObjectRepository.save(mediaObject);
        }

        String protectedUrl = MediaAccessService.MEDIA_FILES_PATH_PREFIX + mediaObjectId;
        return new UploadResult(protectedUrl, protectedUrl, opaqueFileName, MessageType.FILE, true);
    }

    private UploadResult uploadToStorage(MultipartFile file, MessageType messageType) throws IOException {
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || originalFilename.isEmpty()) originalFilename = "file_" + System.currentTimeMillis();

        String extension = "";
        int dotIdx = originalFilename.lastIndexOf('.');
        if (dotIdx >= 0) extension = originalFilename.substring(dotIdx).toLowerCase(Locale.ROOT);
        String uniqueFileName = UUID.randomUUID() + extension;

        String contentType = file.getContentType() != null ? file.getContentType() : MediaAccessService.OCTET_STREAM;
        uploadBytesToSupabase(uniqueFileName, file.getBytes(), contentType);

        String publicUrl = storageUrlService.buildPublicUrl(uniqueFileName);
        return new UploadResult(publicUrl, publicUrl, originalFilename, messageType, false);
    }

    private void uploadBytesToSupabase(String objectKey, byte[] bytes, String contentType) throws IOException {
        String cleanKey = getCleanKey();
        if (cleanKey.isEmpty() || cleanKey.contains("your_supabase_service_role_key_here")) {
            log.error("SUPABASE_SERVICE_ROLE_KEY is not properly set");
            throw new IOException("Supabase storage credentials are missing or invalid");
        }

        String cleanBaseUrl = supabaseUrl != null && supabaseUrl.endsWith("/")
                ? supabaseUrl.substring(0, supabaseUrl.length() - 1) : supabaseUrl;
        String uploadUrl = String.format("%s/storage/v1/object/%s/%s", cleanBaseUrl, bucketName, objectKey);
        try {
            ResponseEntity<String> response = restClient.post()
                    .uri(uploadUrl)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + cleanKey)
                    .header("apikey", cleanKey)
                    .header("x-upsert", "true")
                    .contentType(MediaType.parseMediaType(contentType))
                    .body(bytes)
                    .retrieve()
                    .toEntity(String.class);
            log.info("Uploaded file {} to Supabase Storage with status {}", objectKey, response.getStatusCode());
        } catch (Exception e) {
            log.error("Failed to upload file to Supabase: {}", e.getMessage());
            throw new IOException("Failed to upload file to Supabase storage", e);
        }
    }

    private boolean isRealSupabaseConfigured() {
        String cleanKey = getCleanKey();
        if (cleanKey.isEmpty()
                || cleanKey.contains("your_supabase_service_role_key_here")
                || "dummy-key".equals(cleanKey)) {
            return false;
        }
        if (supabaseUrl == null || supabaseUrl.isBlank() || supabaseUrl.startsWith("http://localhost")) {
            return false;
        }
        return bucketName != null && !bucketName.isBlank();
    }

    public MessageType determineMessageType(String contentType, String fileName) {
        if (contentType != null) {
            String mime = contentType.toLowerCase(Locale.ROOT);
            if (mime.startsWith("image/")) return MessageType.IMAGE;
            if (mime.startsWith("audio/")) return MessageType.VOICE;
            if (mime.startsWith("video/")) return MessageType.VIDEO;
        }
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp")) return MessageType.IMAGE;
            if (lower.endsWith(".m4a") || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".aac") || lower.endsWith(".ogg") || lower.contains("voice_")) return MessageType.VOICE;
            if (lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".avi") || lower.endsWith(".mkv")) return MessageType.VIDEO;
        }
        return MessageType.FILE;
    }

    public record UploadResult(
            String fileUrl,
            String url,
            String originalName,
            MessageType messageType,
            @JsonProperty("isEncrypted") boolean isEncrypted
    ) {
        /** Backwards-compatible constructor for unencrypted callers. */
        public UploadResult(String url, String originalName, MessageType messageType) {
            this(url, url, originalName, messageType, false);
        }
    }
}
