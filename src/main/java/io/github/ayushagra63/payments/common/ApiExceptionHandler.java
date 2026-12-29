package io.github.ayushagra63.payments.common;

import io.github.ayushagra63.payments.auth.ApiKeyController.ApiKeyNotFoundException;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerException;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerUnavailableException;
import io.github.ayushagra63.payments.payment.card.InvalidCardException;
import io.github.ayushagra63.payments.payment.domain.PaymentNotFoundException;
import io.github.ayushagra63.payments.payment.domain.PaymentRuleException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Turns exceptions into RFC 9457 {@code application/problem+json} responses. Every error carries a
 * stable machine-readable {@code code} so clients branch on it instead of parsing messages.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(PaymentNotFoundException.class)
    ProblemDetail notFound(PaymentNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "payment_not_found", "Payment not found", e.getMessage());
    }

    @ExceptionHandler(ApiKeyNotFoundException.class)
    ProblemDetail apiKeyNotFound(ApiKeyNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "api_key_not_found", "API key not found", e.getMessage());
    }

    @ExceptionHandler(PaymentRuleException.class)
    ProblemDetail ruleViolation(PaymentRuleException e) {
        return switch (e.kind()) {
            case INVALID_STATE -> problem(HttpStatus.CONFLICT, "invalid_payment_state",
                    "Operation not allowed in the current payment state", e.getMessage());
            case AMOUNT_NOT_ALLOWED -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "amount_not_allowed",
                    "Amount not allowed", e.getMessage());
        };
    }

    @ExceptionHandler(InvalidCardException.class)
    ProblemDetail invalidCard(InvalidCardException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid_card", "Invalid card", e.getMessage());
    }

    @ExceptionHandler(Money.CurrencyMismatchException.class)
    ProblemDetail currencyMismatch(Money.CurrencyMismatchException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "currency_mismatch", "Currency mismatch", e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badArgument(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid_request", "Invalid request", e.getMessage());
    }

    /**
     * The acquirer gave no answer. Nothing was saved (the transaction rolled back) and an idempotency key is
     * released on a 5xx, so retrying the same request with the same key after {@code Retry-After} is safe.
     */
    @ExceptionHandler(AcquirerUnavailableException.class)
    ResponseEntity<ProblemDetail> acquirerUnavailable(AcquirerUnavailableException e) {
        ProblemDetail pd = problem(HttpStatus.SERVICE_UNAVAILABLE, "acquirer_unavailable", "Card network unavailable",
                e.getMessage());
        pd.setProperty("reason", e.reason().name().toLowerCase(Locale.ROOT));
        long seconds = Math.max(1, (e.retryAfter().toMillis() + 999) / 1000);   // round up, at least 1 s
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .body(pd);
    }

    @ExceptionHandler(AcquirerException.class)
    ProblemDetail acquirer(AcquirerException e) {
        ProblemDetail pd = problem(HttpStatus.BAD_GATEWAY, "acquirer_error", "Card network error", e.getMessage());
        pd.setProperty("responseCode", e.responseCode().code());
        pd.setProperty("retryable", e.responseCode().retryable());
        return pd;
    }

    /** Bean-validation failures: list every bad field so clients can fix them in one round trip. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new TreeMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(fe -> errors.putIfAbsent(fe.getField(), fe.getDefaultMessage()));
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "validation_failed", "Validation failed",
                "One or more fields are invalid");
        pd.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(pd);
    }

    private static ProblemDetail problem(HttpStatus status, String code, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create("urn:problem-type:" + code.replace('_', '-')));
        pd.setTitle(title);
        pd.setProperty("code", code);
        return pd;
    }
}
