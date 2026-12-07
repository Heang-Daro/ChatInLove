package org.dr.dto.request;

import org.dr.model.enums.MessageType;

import java.util.Map;

public record SendMessageRequest(
        String content,
        MessageType messageType,
        Boolean isEncrypted,
        String encryptionAlgorithm,
        Integer senderKeyVersion,
        String encryptionIv,
        Map<String, Object> metadata,
        String callbackData
) {
    /** Backwards-compatible constructor for unencrypted messages. */
    public SendMessageRequest(String content, MessageType messageType) {
        this(content, messageType, false, null, null, null, null, null);
    }

    /** Backwards-compatible constructor without metadata / callbackData. */
    public SendMessageRequest(String content, MessageType messageType, Boolean isEncrypted,
                              String encryptionAlgorithm, Integer senderKeyVersion, String encryptionIv) {
        this(content, messageType, isEncrypted, encryptionAlgorithm, senderKeyVersion, encryptionIv, null, null);
    }
}
