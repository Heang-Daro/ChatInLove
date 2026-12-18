package org.dr.controller;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.MediaObject;
import org.dr.model.User;
import org.dr.repository.MediaObjectRepository;
import org.dr.service.MediaAccessService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;

/**
 * Authenticated protected download endpoint for encrypted (and stored) media blobs.
 * Supports full GET, HEAD, and HTTP Byte-Range (206 Partial Content) requests for
 * ResumableDownloader without exposing storage paths or decryptable plaintext metadata.
 */
@RestController
@RequestMapping("/api/media/files")
@RequiredArgsConstructor
@Slf4j
public class ProtectedMediaController {

    private final MediaObjectRepository mediaObjectRepository;
    private final MediaAccessService mediaAccessService;

    @Value("${supabase.url:}")
    private String supabaseUrl;

    @Value("${supabase.service-role-key:}")
    private String serviceRoleKey;

    @Value("${supabase.bucket.name:}")
    private String bucketName;

    private final RestClient restClient = RestClient.create();

    @RequestMapping(value = "/{opaqueId}", method = RequestMethod.HEAD)
    public ResponseEntity<Void> headMediaObject(
            @AuthenticationPrincipal User principal,
            @PathVariable String opaqueId) throws IOException {

        MediaObject mediaObject = resolveAuthorizedObject(principal, opaqueId);
        if ("LOCAL".equalsIgnoreCase(mediaObject.getStorageBackend())) {
            Path path = Paths.get(mediaObject.getStorageKey());
            if (!Files.exists(path) || !Files.isRegularFile(path)) {
                return ResponseEntity.notFound().build();
            }
            long totalLength = Files.size(path);
            HttpHeaders headers = buildSecurityHeaders(mediaObject, opaqueId);
            headers.setContentLength(totalLength);
            return ResponseEntity.ok().headers(headers).build();
        }

        // Supabase HEAD probe
        HttpHeaders headers = buildSecurityHeaders(mediaObject, opaqueId);
        if (mediaObject.getEncryptedSizeBytes() != null) {
            headers.setContentLength(mediaObject.getEncryptedSizeBytes());
        }
        return ResponseEntity.ok().headers(headers).build();
    }

    @GetMapping("/{opaqueId}")
    public ResponseEntity<Resource> downloadMediaObject(
            @AuthenticationPrincipal User principal,
            @PathVariable String opaqueId,
            @RequestHeader HttpHeaders requestHeaders,
            HttpServletResponse servletResponse) throws IOException {

        MediaObject mediaObject = resolveAuthorizedObject(principal, opaqueId);
        List<HttpRange> ranges = requestHeaders.getRange();

        if ("SUPABASE".equalsIgnoreCase(mediaObject.getStorageBackend())) {
            proxySupabaseDownload(mediaObject, opaqueId, ranges, servletResponse);
            return null;
        }

        Path filePath = Paths.get(mediaObject.getStorageKey());
        if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            return ResponseEntity.notFound().build();
        }

        long totalSize = Files.size(filePath);
        HttpHeaders responseHeaders = buildSecurityHeaders(mediaObject, opaqueId);

        if (ranges == null || ranges.isEmpty()) {
            BoundedFileChannelResource fullResource = new BoundedFileChannelResource(filePath, 0L, totalSize);
            return ResponseEntity.ok()
                    .headers(responseHeaders)
                    .contentLength(totalSize)
                    .body(fullResource);
        }

        HttpRange range = ranges.get(0);
        long start;
        long end;
        try {
            start = range.getRangeStart(totalSize);
            end = Math.min(range.getRangeEnd(totalSize), Math.max(0L, totalSize - 1));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + totalSize)
                    .build();
        }

        if (totalSize == 0 || start < 0 || start >= totalSize || start > end) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + totalSize)
                    .build();
        }

        long rangeLength = end - start + 1;
        BoundedFileChannelResource rangeResource = new BoundedFileChannelResource(filePath, start, rangeLength);
        responseHeaders.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + totalSize);

        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .headers(responseHeaders)
                .contentLength(rangeLength)
                .body(rangeResource);
    }

    private MediaObject resolveAuthorizedObject(User principal, String opaqueId) {
        if (principal == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized");
        }
        if (!MediaAccessService.isValidOpaqueId(opaqueId)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "Media not found");
        }
        MediaObject mediaObject = mediaObjectRepository.findById(opaqueId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Media object not found"));
        if (!mediaAccessService.canAccessMediaObject(principal, mediaObject)) {
            log.warn("[ProtectedMedia] 403 Forbidden: requesterId={} (isBot={}), opaqueId={}, uploaderId={}, convId={}",
                    principal.getId(), principal.isBot(), opaqueId,
                    mediaObject.getUploaderId(), mediaObject.getConversationId());
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Access denied to this media object");
        }
        return mediaObject;
    }

    private HttpHeaders buildSecurityHeaders(MediaObject mediaObject, String opaqueId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set("X-Content-Type-Options", "nosniff");

        if (mediaObject.isEncrypted()) {
            headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
            headers.setCacheControl(CacheControl.noStore().cachePrivate());
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(MediaAccessService.generateOpaqueEncryptedFilename(opaqueId))
                    .build());
        } else {
            MediaType mt;
            try {
                mt = MediaType.parseMediaType(mediaObject.getContentType());
            } catch (Exception e) {
                mt = MediaType.APPLICATION_OCTET_STREAM;
            }
            headers.setContentType(mt);
            headers.setCacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePrivate());
        }
        return headers;
    }

    private void proxySupabaseDownload(MediaObject mediaObject,
                                       String opaqueId,
                                       List<HttpRange> ranges,
                                       HttpServletResponse servletResponse) {
        String cleanKey = cleanSupabaseKey();
        String base = supabaseUrl != null && supabaseUrl.endsWith("/")
                ? supabaseUrl.substring(0, supabaseUrl.length() - 1) : supabaseUrl;
        String url = String.format("%s/storage/v1/object/%s/%s", base, bucketName, mediaObject.getStorageKey());

        RestClient.RequestHeadersSpec<?> reqSpec = restClient.get()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + cleanKey)
                .header("apikey", cleanKey);

        if (ranges != null && !ranges.isEmpty()) {
            reqSpec = reqSpec.header(HttpHeaders.RANGE, HttpRange.toString(ranges));
        }

        reqSpec.exchange((req, res) -> {
            int statusCode = res.getStatusCode().value();
            if (statusCode >= 400) {
                log.warn("[ProtectedMedia] Supabase returned HTTP {} for opaqueId={}, storageKey={}",
                        statusCode, opaqueId, mediaObject.getStorageKey());
            }
            HttpHeaders secHeaders = buildSecurityHeaders(mediaObject, opaqueId);
            servletResponse.setStatus(statusCode);
            secHeaders.forEach((k, vals) -> {
                for (String v : vals) {
                    servletResponse.addHeader(k, v);
                }
            });
            String contentRange = res.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE);
            if (contentRange != null) {
                servletResponse.setHeader(HttpHeaders.CONTENT_RANGE, contentRange);
            }
            long len = res.getHeaders().getContentLength();
            if (len >= 0) {
                servletResponse.setContentLengthLong(len);
            }
            try (InputStream body = res.getBody()) {
                body.transferTo(servletResponse.getOutputStream());
            }
            return null;
        });
    }

    private String cleanSupabaseKey() {
        if (serviceRoleKey == null) return "";
        String key = serviceRoleKey.trim();
        if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
            key = key.substring(1, key.length() - 1).trim();
        }
        if (key.toLowerCase(Locale.ROOT).startsWith("bearer ")) key = key.substring(7).trim();
        return key;
    }

    /**
     * Synchronous zero-heap bounded resource reading exact [offset, offset + length) slice from FileChannel.
     */
    private static final class BoundedFileChannelResource extends InputStreamResource {
        private final long expectedLength;

        BoundedFileChannelResource(Path path, long offset, long length) throws IOException {
            super(new BoundedChannelInputStream(FileChannel.open(path, StandardOpenOption.READ), offset, length));
            this.expectedLength = length;
        }

        @Override
        public long contentLength() {
            return expectedLength;
        }
    }

    private static final class BoundedChannelInputStream extends InputStream {
        private final FileChannel channel;
        private long remaining;

        BoundedChannelInputStream(FileChannel channel, long offset, long length) throws IOException {
            this.channel = channel;
            this.remaining = length;
            this.channel.position(offset);
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            byte[] single = new byte[1];
            int n = read(single, 0, 1);
            return n == -1 ? -1 : (single[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            ByteBuffer buf = ByteBuffer.wrap(b, off, toRead);
            int read = channel.read(buf);
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
