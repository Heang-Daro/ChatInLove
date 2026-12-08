package org.dr.exception;

/**
 * Thrown when the SHA-256 digest of an uploaded blob does not match the client-supplied fileHash.
 * Mapped to HTTP 422 Unprocessable Entity by {@link GlobalExceptionHandler}.
 */
public class ChecksumMismatchException extends RuntimeException {
    public ChecksumMismatchException(String message) {
        super(message);
    }
}
