package io.github.ayushagra63.payments.payment.acquirer;

import java.time.Duration;

/**
 * The acquirer gave no answer: it timed out, failed, or the circuit breaker is not letting calls through.
 *
 * <p>Different from {@link AcquirerException}, where the acquirer <em>did</em> answer with a response code.
 * Here the outcome is unknown or the call was never made, so the client should try again later.
 */
public class AcquirerUnavailableException extends RuntimeException {

    public enum Reason {
        /** No answer within the time limit. The acquirer may still have processed the request. */
        TIMEOUT,
        /** Too many recent failures: calls are refused without reaching the acquirer. */
        CIRCUIT_OPEN,
        /** The call failed with an error (connection refused, malformed response, ...). */
        ERROR
    }

    private final Reason reason;
    private final Duration retryAfter;

    public AcquirerUnavailableException(String operation, Reason reason, Duration retryAfter, Throwable cause) {
        super("Acquirer unavailable for " + operation + ": " + reason, cause);
        this.reason = reason;
        this.retryAfter = retryAfter;
    }

    public Reason reason() {
        return reason;
    }

    /** A hint for clients: how long to wait before trying again. */
    public Duration retryAfter() {
        return retryAfter;
    }
}
