package org.dr.exception;

/**
 * Thrown when a client attempts to send an end-to-end encrypted message (isEncrypted=true)
 * to a bot in a private conversation.
 */
public class BotE2eeUnsupportedException extends RuntimeException {
    public BotE2eeUnsupportedException(String message) {
        super(message);
    }
}
