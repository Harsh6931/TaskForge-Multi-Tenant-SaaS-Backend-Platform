package com.taskforge.common.exception;

/**
 * The webhook body was not signed by Stripe with our webhook secret (forged, altered
 * in transit, or too old). Mapped to 400 so the sender is told the request itself is bad.
 */
public class InvalidStripeSignatureException extends RuntimeException {
    public InvalidStripeSignatureException() {
        super("Stripe webhook signature verification failed");
    }
}
