package org.dr.dto.request;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitUploadRequest {

    @Size(max = 255, message = "fileName must be at most 255 characters")
    private String fileName;

    @Size(max = 128, message = "mimeType must be at most 128 characters")
    private String mimeType;

    @NotNull(message = "Total size is required")
    @Positive(message = "Total size must be positive")
    private Long totalSize;

    @Pattern(
            regexp = "^$|^[a-fA-F0-9]{64}$",
            message = "fileHash must be a valid 64-character SHA-256 hex digest"
    )
    private String fileHash;

    @JsonProperty("isEncrypted")
    @JsonAlias("encrypted")
    private Boolean isEncrypted;

    @Size(max = 255, message = "conversationId must be at most 255 characters")
    private String conversationId;

    /** Backwards-compatible constructor matching legacy 4-arg call sites. */
    public InitUploadRequest(String fileName, String mimeType, Long totalSize, String fileHash) {
        this.fileName = fileName;
        this.mimeType = mimeType;
        this.totalSize = totalSize;
        this.fileHash = fileHash;
    }

    @AssertTrue(message = "fileName is required for unencrypted uploads")
    public boolean isFileNameValid() {
        if (Boolean.TRUE.equals(isEncrypted)) {
            return true;
        }
        return fileName != null && !fileName.isBlank();
    }

    @AssertTrue(message = "mimeType is required for unencrypted uploads")
    public boolean isMimeTypeValid() {
        if (Boolean.TRUE.equals(isEncrypted)) {
            return true;
        }
        return mimeType != null && !mimeType.isBlank();
    }
}
