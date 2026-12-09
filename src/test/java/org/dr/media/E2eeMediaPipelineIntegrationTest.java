package org.dr.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.dr.dto.request.InitUploadRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.MessageResponse;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.DeviceSession;
import org.dr.model.MediaObject;
import org.dr.model.MediaUploadSession;
import org.dr.model.User;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.DeviceType;
import org.dr.model.enums.MessageType;
import org.dr.model.enums.UserRole;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.DeviceSessionRepository;
import org.dr.repository.MediaObjectRepository;
import org.dr.repository.MediaUploadSessionRepository;
import org.dr.repository.UserRepository;
import org.dr.service.FcmService;
import org.dr.service.JwtService;
import org.dr.service.PresenceService;
import org.dr.ws.ChatSocketController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:e2ee_media_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.jwt.secret=chatinlove-e2ee-media-test-secret-key-at-least-32-chars",
        "supabase.url=http://localhost",
        "supabase.service-role-key=dummy-key",
        "supabase.bucket.name=dummy-bucket",
        "app.firebase.key=",
        "app.upload.dir=./target/test-e2ee-uploads/",
        "app.upload.temp-dir=./target/test-e2ee-uploads/temp/",
        "app.upload.hls-dir=./target/test-e2ee-uploads/hls/",
        "app.security.rate-limit.login-max-attempts=50",
        "app.security.whitelist-ips=127.0.0.1"
})
@AutoConfigureMockMvc
class E2eeMediaPipelineIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository conversationMemberRepository;
    @Autowired private DeviceSessionRepository deviceSessionRepository;
    @Autowired private MediaUploadSessionRepository uploadSessionRepository;
    @Autowired private MediaObjectRepository mediaObjectRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;
    @Autowired private PresenceService presenceService;
    @Autowired private ChatSocketController chatSocketController;

    @SpyBean private SimpMessagingTemplate messagingTemplate;
    @SpyBean private FcmService fcmService;

    private User alice;
    private User bob;
    private User stranger;
    private Conversation sharedConversation;
    private String aliceToken;
    private String bobToken;
    private String strangerToken;

    @BeforeEach
    void setUp() {
        reset(messagingTemplate);
        alice = createUser("alice.e2ee@chatinlove.test", "alice_e2ee", null);
        bob = createUser("bob.e2ee@chatinlove.test", "bob_e2ee", "fcm-bob-e2ee-token");
        stranger = createUser("stranger.e2ee@chatinlove.test", "stranger_e2ee", null);

        aliceToken = issueToken(alice);
        bobToken = issueToken(bob);
        strangerToken = issueToken(stranger);

        sharedConversation = conversationRepository.findByPrivateKey(orderedKey(alice.getId(), bob.getId()))
                .orElseGet(() -> {
                    Conversation conv = conversationRepository.save(Conversation.builder()
                            .type(ConversationType.PRIVATE)
                            .privateKey(orderedKey(alice.getId(), bob.getId()))
                            .requesterId(alice.getId())
                            .status(ConversationStatus.ACCEPTED)
                            .build());
                    conversationMemberRepository.save(ConversationMember.builder()
                            .conversation(conv).user(alice).role(ConversationMemberRole.MEMBER).build());
                    conversationMemberRepository.save(ConversationMember.builder()
                            .conversation(conv).user(bob).role(ConversationMemberRole.MEMBER).build());
                    return conv;
                });

        // Ensure Bob is offline for FCM notification preview test
        presenceService.onDisconnect(bob.getId(), "ws-bob");
    }

    @AfterEach
    void cleanupDirs() throws Exception {
        Path testRoot = Paths.get("./target/test-e2ee-uploads/");
        if (Files.exists(testRoot)) {
            try (var stream = Files.walk(testRoot)) {
                stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    private User createUser(String email, String username, String fcmToken) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.save(User.builder()
                .email(email)
                .username(username)
                .passwordHash(passwordEncoder.encode("SecretPass123!"))
                .role(UserRole.USER)
                .authProvider("LOCAL")
                .fcmToken(fcmToken)
                .build()));
    }

    private String issueToken(User user) {
        DeviceSession session = deviceSessionRepository.save(DeviceSession.builder()
                .user(user)
                .deviceName("FlutterTest")
                .deviceType(DeviceType.ANDROID)
                .ipAddress("127.0.0.1")
                .userAgent("FlutterTest")
                .lastActiveAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .refreshTokenHash("rt-" + user.getId())
                .revoked(false)
                .build());
        return jwtService.generateAccessToken(user.getId(), session.getId());
    }

    private static String orderedKey(String a, String b) {
        return a.compareTo(b) < 0 ? a + "_" + b : b + "_" + a;
    }

    private static byte[] randomCiphertextBytes(int len) {
        byte[] bytes = new byte[len];
        new Random(42L + len).nextBytes(bytes);
        return bytes;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    @DisplayName("1. Resumable chunked encrypted upload -> opaque enc_*.bin, SHA-256 verified, protected Range download")
    void resumableEncryptedChunkedUploadAndProtectedDownload() throws Exception {
        byte[] ciphertext = randomCiphertextBytes(2500);
        String expectedHash = sha256Hex(ciphertext);

        // Init chunked encrypted session even with secret client filename & video mime
        InitUploadRequest initReq = InitUploadRequest.builder()
                .fileName("secret_honeymoon_video.mp4")
                .mimeType("video/mp4")
                .totalSize((long) ciphertext.length)
                .fileHash(expectedHash)
                .isEncrypted(true)
                .build();

        MvcResult initRes = mockMvc.perform(post("/api/media/uploads")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.uploadId").isNotEmpty())
                .andExpect(jsonPath("$.uploadOffset").value(0))
                .andReturn();

        String uploadId = objectMapper.readTree(initRes.getResponse().getContentAsString())
                .get("uploadId").asText();

        // Security invariant: DB must NEVER store originalFilename or video/mp4 when encrypted
        MediaUploadSession dbSession = uploadSessionRepository.findById(uploadId).orElseThrow();
        assertThat(dbSession.isEncrypted()).isTrue();
        assertThat(dbSession.getFileName()).startsWith("enc_").endsWith(".bin");
        assertThat(dbSession.getFileName()).doesNotContain("secret_honeymoon_video");
        assertThat(dbSession.getContentType()).isEqualTo("application/octet-stream");
        assertThat(dbSession.getMimeType()).isEqualTo("application/octet-stream");

        // Chunk 1: first 1000 bytes
        byte[] chunk1 = Arrays.copyOfRange(ciphertext, 0, 1000);
        mockMvc.perform(patch("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + aliceToken)
                        .header("Upload-Offset", "0")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(chunk1))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Upload-Offset", "1000"));

        // Non-owner cannot probe HEAD offset
        mockMvc.perform(head("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + strangerToken))
                .andExpect(status().isForbidden());

        // Owner HEAD confirms offset 1000
        mockMvc.perform(head("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Upload-Offset", "1000"));

        // Chunk 2: remaining 1500 bytes completes upload
        byte[] chunk2 = Arrays.copyOfRange(ciphertext, 1000, ciphertext.length);
        MvcResult finalRes = mockMvc.perform(patch("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + aliceToken)
                        .header("Upload-Offset", "1000")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(chunk2))
                .andExpect(status().isOk())
                .andExpect(header().string("Upload-Offset", String.valueOf(ciphertext.length)))
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.isEncrypted").value(true))
                .andExpect(jsonPath("$.hlsUrl").value(nullValue()))
                .andExpect(jsonPath("$.fileUrl", containsString("/api/media/files/")))
                .andReturn();

        JsonNode finalJson = objectMapper.readTree(finalRes.getResponse().getContentAsString());
        String fileUrl = finalJson.get("fileUrl").asText();
        String opaqueId = fileUrl.substring("/api/media/files/".length());

        MediaObject mediaObj = mediaObjectRepository.findById(opaqueId).orElseThrow();
        assertThat(mediaObj.isEncrypted()).isTrue();
        assertThat(mediaObj.getEncryptedSizeBytes()).isEqualTo(ciphertext.length);
        assertThat(mediaObj.getEncryptedSha256()).isEqualTo(expectedHash);
        assertThat(mediaObj.getContentType()).isEqualTo("application/octet-stream");
        assertThat(mediaObj.getStorageKey()).contains("enc_" + opaqueId + ".bin");

        // Legacy unauthenticated /api/media/stream/{uploadId} must REFUSE encrypted objects
        mockMvc.perform(get("/api/media/stream/" + uploadId))
                .andExpect(status().isForbidden());

        // Protected download: 401 without JWT
        mockMvc.perform(get(fileUrl))
                .andExpect(status().isUnauthorized());

        // Protected download: 403 for unrelated stranger
        mockMvc.perform(get(fileUrl)
                        .header("Authorization", "Bearer " + strangerToken))
                .andExpect(status().isForbidden());

        // Protected download: HEAD + full GET for Bob (shares conversation with Alice)
        mockMvc.perform(head(fileUrl)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Length", String.valueOf(ciphertext.length)))
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", containsString("no-store")));

        MvcResult fullDownload = mockMvc.perform(get(fileUrl)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Content-Length", String.valueOf(ciphertext.length)))
                .andReturn();
        assertThat(fullDownload.getResponse().getContentAsByteArray()).isEqualTo(ciphertext);

        // Protected download: HTTP Range 206 Partial Content
        MvcResult part1 = mockMvc.perform(get(fileUrl)
                        .header("Authorization", "Bearer " + bobToken)
                        .header("Range", "bytes=0-999"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Range", "bytes 0-999/" + ciphertext.length))
                .andExpect(header().string("Content-Length", "1000"))
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        assertThat(part1.getResponse().getContentAsByteArray()).isEqualTo(chunk1);

        MvcResult part2 = mockMvc.perform(get(fileUrl)
                        .header("Authorization", "Bearer " + bobToken)
                        .header("Range", "bytes=1000-" + (ciphertext.length - 1)))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 1000-2499/" + ciphertext.length))
                .andExpect(header().string("Content-Length", "1500"))
                .andReturn();
        assertThat(part2.getResponse().getContentAsByteArray()).isEqualTo(chunk2);

        // Unsatisfiable Range returns 416
        mockMvc.perform(get(fileUrl)
                        .header("Authorization", "Bearer " + bobToken)
                        .header("Range", "bytes=999999-"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
    }

    @Test
    @DisplayName("2. Chunked upload rejects SHA-256 mismatch with 422 Unprocessable Entity")
    void chunkedUploadChecksumMismatchReturns422() throws Exception {
        byte[] ciphertext = randomCiphertextBytes(512);
        String wrongHash = "a".repeat(64);

        InitUploadRequest initReq = InitUploadRequest.builder()
                .fileName("blob.bin")
                .mimeType("application/octet-stream")
                .totalSize((long) ciphertext.length)
                .fileHash(wrongHash)
                .isEncrypted(true)
                .build();

        MvcResult initRes = mockMvc.perform(post("/api/media/uploads")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initReq)))
                .andExpect(status().isCreated())
                .andReturn();

        String uploadId = objectMapper.readTree(initRes.getResponse().getContentAsString())
                .get("uploadId").asText();

        mockMvc.perform(patch("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + aliceToken)
                        .header("Upload-Offset", "0")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(ciphertext))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value("422"))
                .andExpect(jsonPath("$.error").value("CHECKSUM_MISMATCH"));

        MediaUploadSession failed = uploadSessionRepository.findById(uploadId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(MediaUploadSession.UploadStatus.FAILED);
    }

    @Test
    @DisplayName("3. Multipart /api/files/upload handles encrypted random blobs + verifies SHA-256")
    void multipartEncryptedUploadWorksAndRejectsBadHash() throws Exception {
        byte[] ciphertext = randomCiphertextBytes(1024);
        String validHash = sha256Hex(ciphertext);

        // Even with a .jpg original name & image/jpeg claim, random bytes bypass parsers & store opaque enc_*.bin
        MockMultipartFile filePart = new MockMultipartFile(
                "file",
                "private_selfie.jpg",
                "image/jpeg",
                ciphertext
        );

        MvcResult okRes = mockMvc.perform(multipart("/api/files/upload")
                        .file(filePart)
                        .param("isEncrypted", "true")
                        .param("fileHash", validHash)
                        .param("conversationId", sharedConversation.getId())
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileUrl", containsString("/api/media/files/")))
                .andExpect(jsonPath("$.url", containsString("/api/media/files/")))
                .andExpect(jsonPath("$.isEncrypted").value(true))
                .andReturn();

        JsonNode json = objectMapper.readTree(okRes.getResponse().getContentAsString());
        assertThat(json.get("fileUrl").asText()).isEqualTo(json.get("url").asText());
        assertThat(json.get("originalName").asText()).startsWith("enc_").endsWith(".bin");
        assertThat(json.get("originalName").asText()).doesNotContain("private_selfie");

        // Mismatch SHA-256 returns 422
        mockMvc.perform(multipart("/api/files/upload")
                        .file(filePart)
                        .param("isEncrypted", "true")
                        .param("fileHash", "b".repeat(64))
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("CHECKSUM_MISMATCH"));
    }

    @Test
    @DisplayName("4. E2EE IMAGE/VIDEO messages support >16KB JSON envelopes, skip URL sanitization, broadcast STOMP, and redact FCM previews")
    void encryptedMediaMessagesRestStompAndRedactedFcm() throws Exception {
        // Spy HTTP FCM dispatch so no external Firebase call fails, while capturing exact preview & data
        doNothing().when(fcmService).sendDataPush(anyString(), anyMap());

        // Build > 20 KB E2EE JSON envelope simulating multi-device selfKeys + group recipients
        String largePadding = "K".repeat(20_000);
        String imageEnvelopeJson = "{\"v\":2,\"mediaUrl\":\"/api/media/files/sample1234567890abcd\","
                + "\"aesKey\":\"wrappedAesKey\",\"iv\":\"randomIv12\",\"sha256Checksum\":\"" + "c".repeat(64)
                + "\",\"mimeType\":\"image/webp\",\"fileSize\":204800,\"selfKeys\":\"" + largePadding + "\"}";

        String payload = objectMapper.writeValueAsString(new SendMessageRequest(
                imageEnvelopeJson,
                MessageType.IMAGE,
                true,
                "X25519-AES-256-GCM",
                3,
                "ivBase64=="
        ));

        MvcResult sendImgRes = mockMvc.perform(post("/api/conversations/" + sharedConversation.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("IMAGE"))
                .andExpect(jsonPath("$.content").value(imageEnvelopeJson))
                .andExpect(jsonPath("$.isEncrypted").value(true))
                .andExpect(jsonPath("$.encryptionAlgorithm").value("X25519-AES-256-GCM"))
                .andExpect(jsonPath("$.senderKeyVersion").value(3))
                .andExpect(jsonPath("$.encryptionIv").value("ivBase64=="))
                .andReturn();

        // Verify verbatim broadcast via STOMP /topic/conversations/{id} and /user/queue/conversations
        ArgumentCaptor<MessageResponse> topicCaptor = ArgumentCaptor.forClass(MessageResponse.class);
        verify(messagingTemplate, atLeastOnce())
                .convertAndSend(eq("/topic/conversations/" + sharedConversation.getId()), topicCaptor.capture());
        assertThat(topicCaptor.getValue().content()).isEqualTo(imageEnvelopeJson);
        assertThat(topicCaptor.getValue().isEncrypted()).isTrue();
        assertThat(topicCaptor.getValue().type()).isEqualTo(MessageType.IMAGE);

        verify(messagingTemplate, atLeastOnce())
                .convertAndSendToUser(eq(bob.getId()), eq("/queue/conversations"), any(MessageResponse.class));

        // Verify MessageService never forwards ciphertext JSON to FCM when isEncrypted=true
        verify(fcmService, atLeastOnce()).sendNewMessageToUser(
                eq(bob.getId()),
                eq(sharedConversation.getId()),
                anyString(),
                eq(alice.getId()),
                eq(alice.getUsername()),
                anyString(),
                eq(true),
                eq(MessageType.IMAGE),
                isNull()
        );

        // Also test STOMP /app/chat.send/{id} with encrypted VIDEO using JSON "type" alias
        String videoEnvelopeJson = "{\"v\":2,\"mediaUrl\":\"/api/media/files/video1234567890abcd\","
                + "\"aesKey\":\"videoKey\",\"iv\":\"videoIv\",\"mimeType\":\"video/mp4\",\"fileSize\":5242880}";
        SendMessageRequest videoReq = objectMapper.readValue(
                "{\"type\":\"VIDEO\",\"isEncrypted\":true,\"encryptionAlgorithm\":\"X25519-AES-256-GCM\","
                        + "\"senderKeyVersion\":4,\"encryptionIv\":\"vidIv==\",\"content\":"
                        + objectMapper.writeValueAsString(videoEnvelopeJson) + "}",
                SendMessageRequest.class
        );
        chatSocketController.sendMessage(sharedConversation.getId(), videoReq, () -> alice.getId());

        verify(fcmService, atLeastOnce()).sendNewMessageToUser(
                eq(bob.getId()),
                eq(sharedConversation.getId()),
                anyString(),
                eq(alice.getId()),
                eq(alice.getUsername()),
                anyString(),
                eq(true),
                eq(MessageType.VIDEO),
                isNull()
        );

        // Verify oversized (>65536 chars) content is rejected with 400 BAD_REQUEST
        String oversizedEnvelope = "{\"data\":\"" + "Z".repeat(66_000) + "\"}";
        mockMvc.perform(post("/api/conversations/" + sharedConversation.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SendMessageRequest(
                                oversizedEnvelope, MessageType.IMAGE, true, "AES-GCM", 1, "iv"
                        ))))
                .andExpect(status().isBadRequest());

        assertThat(sendImgRes.getResponse().getContentAsString()).isNotEmpty();
    }

    @Test
    @DisplayName("5. Legacy unencrypted chunked upload & unencrypted IMAGE message remain 100% backward compatible")
    void legacyUnencryptedMediaRemainsCompatible() throws Exception {
        byte[] legacyBytes = randomCiphertextBytes(400);
        InitUploadRequest initReq = new InitUploadRequest("photo.jpg", "image/jpeg", (long) legacyBytes.length, null);

        MvcResult initRes = mockMvc.perform(post("/api/media/uploads")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initReq)))
                .andExpect(status().isCreated())
                .andReturn();

        String uploadId = objectMapper.readTree(initRes.getResponse().getContentAsString())
                .get("uploadId").asText();

        mockMvc.perform(patch("/api/media/uploads/" + uploadId)
                        .header("Authorization", "Bearer " + aliceToken)
                        .header("Upload-Offset", "0")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(legacyBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileUrl").value("/api/media/stream/" + uploadId))
                .andExpect(jsonPath("$.isEncrypted").value(false));

        // Legacy unauthenticated /api/media/stream/{uploadId} still works for unencrypted media
        mockMvc.perform(get("/api/media/stream/" + uploadId))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Type", "image/jpeg"));

        // Legacy unencrypted relative Supabase path still expands to absolute URL
        mockMvc.perform(post("/api/conversations/" + sharedConversation.getId() + "/messages")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageType\":\"IMAGE\",\"isEncrypted\":false,"
                                + "\"content\":\"/storage/v1/object/public/dummy-bucket/legacy.jpg\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.isEncrypted").value(false))
                .andExpect(jsonPath("$.content").value("http://localhost/storage/v1/object/public/dummy-bucket/legacy.jpg"));
    }

    @Test
    @DisplayName("6. FCM push preview redacts encrypted JSON envelopes by MessageType")
    void fcmPushPreviewRedactsEncryptedMediaByType() {
        List<String[]> captured = new java.util.ArrayList<>();
        FcmService recordingFcm = new FcmService() {
            @Override
            public List<String> resolveFcmTokensForUser(String userId) {
                return List.of("fcm-test-device-token");
            }

            @Override
            protected void sendChatMessagePush(String fcmToken, String title, String body, java.util.Map<String, String> data) {
                captured.add(new String[]{body, data.get("preview"), data.get("body")});
            }
        };

        String secretJson = "{\"mediaUrl\":\"/api/media/files/secret\",\"aesKey\":\"k\",\"iv\":\"i\"}";
        recordingFcm.sendNewMessageToUser("u1", "c1", "m1", "s1", "Alice", "Alice", true, MessageType.IMAGE, secretJson);
        recordingFcm.sendNewMessageToUser("u1", "c1", "m2", "s1", "Alice", "Alice", true, MessageType.VIDEO, secretJson);
        recordingFcm.sendNewMessageToUser("u1", "c1", "m3", "s1", "Alice", "Alice", true, MessageType.TEXT, secretJson);

        assertThat(captured).hasSize(3);
        assertThat(captured.get(0)).containsExactly("\uD83D\uDD12 New encrypted photo", "\uD83D\uDD12 New encrypted photo", "\uD83D\uDD12 New encrypted photo");
        assertThat(captured.get(1)).containsExactly("\uD83D\uDD12 New encrypted video", "\uD83D\uDD12 New encrypted video", "\uD83D\uDD12 New encrypted video");
        assertThat(captured.get(2)).containsExactly("\uD83D\uDD12 New encrypted message", "\uD83D\uDD12 New encrypted message", "\uD83D\uDD12 New encrypted message");
    }
}
