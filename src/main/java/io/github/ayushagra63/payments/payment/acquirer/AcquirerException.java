package io.github.ayushagra63.payments.payment.acquirer;

/** The acquirer rejected or could not process a follow-up operation (capture, void, refund). */
public class AcquirerException extends RuntimeException {

    private final ResponseCode responseCode;

    public AcquirerException(String operation, ResponseCode responseCode) {
        super("Acquirer rejected " + operation + ": " + responseCode.code() + " " + responseCode.description());
        this.responseCode = responseCode;
    }

    public ResponseCode responseCode() {
        return responseCode;
    }
}
