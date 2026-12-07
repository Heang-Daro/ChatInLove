package org.dr.dto.request;

import org.dr.model.enums.MessageType;

public record SendMessageRequest(
        String content,
        MessageType messageType,
        Boolean isEncrypted,
        String encryptionAlgorithm,
        Integer senderKeyVersion,
        String encryptionIv
) {
    /** Backwards-compatible constructor for unencrypted messages. */
    public SendMessageRequest(String content, MessageType messageType) {
        this(content, messageType, false, null, null, null);
    }
}
