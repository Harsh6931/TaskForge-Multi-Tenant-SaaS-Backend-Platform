package com.taskforge.common.exception;

/**
 * A checkout cannot be started in the tenant's current billing state — e.g. checking
 * out the FREE plan, or a tenant that already has an active paid subscription (a second
 * checkout would bill them twice). Mapped to 409 Conflict.
 */
public class InvalidCheckoutRequestException extends RuntimeException {
    public InvalidCheckoutRequestException(String message) {
        super(message);
    }
}
