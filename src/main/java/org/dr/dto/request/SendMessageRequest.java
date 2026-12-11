package org.dr.dto.request;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;
import org.dr.model.enums.MessageType;

import java.util.Map;

public record SendMessageRequest(
        @Size(max = 65536, message = "content must be at most 65536 characters")
        String content,

        @JsonAlias("type")
        MessageType messageType,

        @JsonProperty("isEncrypted")
        @JsonAlias("encrypted")
        Boolean isEncrypted,

        @Size(max = 64, message = "encryptionAlgorithm must be at most 64 characters")
        String encryptionAlgorithm,

        Integer senderKeyVersion,

        @Size(max = 255, message = "encryptionIv must be at most 255 characters")
        String encryptionIv,

        Map<String, Object> metadata,

        @Size(max = 256, message = "callbackData must be at most 256 characters")
        String callbackData,

        @Size(max = 36, message = "replyToMessageId must be at most 36 characters")
        String replyToMessageId
) {
    /** Backwards-compatible constructor for unencrypted messages. */
    public SendMessageRequest(String content, MessageType messageType) {
        this(content, messageType, false, null, null, null, null, null, null);
    }

    /** Backwards-compatible constructor without replyToMessageId. */
    public SendMessageRequest(String content, MessageType messageType, Boolean isEncrypted,
                              String encryptionAlgorithm, Integer senderKeyVersion, String encryptionIv,
                              Map<String, Object> metadata, String callbackData) {
        this(content, messageType, isEncrypted, encryptionAlgorithm, senderKeyVersion, encryptionIv, metadata, callbackData, null);
    }

    /** Backwards-compatible constructor without metadata / callbackData / replyToMessageId. */
    public SendMessageRequest(String content, MessageType messageType, Boolean isEncrypted,
                              String encryptionAlgorithm, Integer senderKeyVersion, String encryptionIv) {
        this(content, messageType, isEncrypted, encryptionAlgorithm, senderKeyVersion, encryptionIv, null, null, null);
    }

    @AssertTrue(message = "Unencrypted message content must not exceed 16384 characters")
    public boolean isContentLengthValidForEncryptionMode() {
        if (content == null) {
            return true;
        }
        if (Boolean.TRUE.equals(isEncrypted)) {
            return content.length() <= 65536;
        }
        return content.length() <= 16384;
    }
}
