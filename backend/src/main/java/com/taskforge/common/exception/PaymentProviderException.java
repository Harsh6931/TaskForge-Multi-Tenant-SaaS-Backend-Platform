package com.taskforge.common.exception;

/**
 * The payment provider (Stripe) failed or rejected our API call. Mapped to
 * 502 Bad Gateway: the fault is upstream, not in the client's request.
 */
public class PaymentProviderException extends RuntimeException {
    public PaymentProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
