package org.dr.exception;

/**
 * Thrown when end-to-end encryption (E2EE) is required for a message or edit
 * and the client omitted encryption flags or specified a disallowed algorithm.
 */
public class E2eeRequiredException extends RuntimeException {
    public E2eeRequiredException(String message) {
        super(message);
    }
}
