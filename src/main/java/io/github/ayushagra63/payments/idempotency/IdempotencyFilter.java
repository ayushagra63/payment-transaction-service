package io.github.ayushagra63.payments.idempotency;

import io.github.ayushagra63.payments.common.Problems;
import io.github.ayushagra63.payments.idempotency.IdempotencyStore.Acquired;
import io.github.ayushagra63.payments.idempotency.IdempotencyStore.InProgress;
import io.github.ayushagra63.payments.idempotency.IdempotencyStore.Mismatch;
import io.github.ayushagra63.payments.idempotency.IdempotencyStore.Replay;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Stripe-style idempotent POSTs.
 *
 * <ol>
 *   <li>No {@code Idempotency-Key} header: the request passes straight through.</li>
 *   <li>First use of a key: claim it, run the request, store the response.</li>
 *   <li>Same key, same request, finished: replay the stored response with {@code Idempotent-Replayed: true}.</li>
 *   <li>Same key, same request, still running: {@code 409} with {@code Retry-After}.</li>
 *   <li>Same key, different request: {@code 422} — almost always a client bug.</li>
 * </ol>
 *
 * Only <em>final</em> outcomes are stored. Validation failures (400), throttling (429) and server
 * errors (5xx) release the key, because nothing happened and the client should be free to retry.
 *
 * <p>Responses marked {@code Cache-Control: no-store} (they carry a secret, such as a new API key or webhook
 * signing secret) are never stored either: keeping them would leave the secret in plaintext in the
 * idempotency table for 24 hours. The key is released instead, so a retry creates a fresh one.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);
    private static final Pattern VALID_KEY = Pattern.compile("[\\x21-\\x7E]{1,255}");   // printable ASCII, no spaces

    private final IdempotencyStore store;
    private final CurrentMerchant merchant;
    private final IdempotencyProperties props;

    public IdempotencyFilter(IdempotencyStore store, CurrentMerchant merchant, IdempotencyProperties props) {
        this.store = store;
        this.merchant = merchant;
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || request.getHeader(HEADER) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        if (!VALID_KEY.matcher(key).matches()) {
            Problems.write(response, HttpStatus.BAD_REQUEST, "invalid_idempotency_key",
                    "Idempotency-Key must be 1-255 printable ASCII characters without spaces");
            return;
        }

        byte[] body = request.getInputStream().readNBytes(props.maxBodyBytes() + 1);
        if (body.length > props.maxBodyBytes()) {
            Problems.write(response, HttpStatus.CONTENT_TOO_LARGE, "request_too_large",
                    "Request body exceeds " + props.maxBodyBytes() + " bytes");
            return;
        }

        String method = request.getMethod();
        String path = request.getRequestURI();
        String merchantId = merchant.id();
        String fingerprint = RequestFingerprint.of(method, path, body);

        switch (store.claim(merchantId, key, method, path, fingerprint)) {
            case Mismatch m -> Problems.write(response, HttpStatus.UNPROCESSABLE_CONTENT, "idempotency_key_reused",
                    "This Idempotency-Key was already used with a different request");
            case InProgress p -> {
                response.setHeader("Retry-After", "1");
                Problems.write(response, HttpStatus.CONFLICT, "idempotency_request_in_progress",
                        "A request with this Idempotency-Key is still being processed");
            }
            case Replay r -> replay(response, r);
            case Acquired a -> execute(new CachedBodyRequest(request, body), response, chain, merchantId, key, a);
        }
    }

    private void execute(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
                         String merchantId, String key, Acquired claim) throws ServletException, IOException {
        var captured = new ContentCachingResponseWrapper(response);
        boolean finished = false;
        try {
            chain.doFilter(request, captured);
            finished = true;
        } finally {
            int status = captured.getStatus();
            if (finished && isFinalOutcome(status) && !containsSecret(captured)) {
                store.complete(merchantId, key, claim.lockToken(), status,
                        new String(captured.getContentAsByteArray(), StandardCharsets.UTF_8),
                        captured.getContentType(), captured.getHeader("Location"));
            } else {
                log.debug("Releasing idempotency key {} after status {}", key, status);
                store.release(merchantId, key, claim.lockToken());
            }
            captured.copyBodyToResponse();
        }
    }

    static boolean isFinalOutcome(int status) {
        return status < 500 && status != 400 && status != 429;
    }

    private static boolean containsSecret(HttpServletResponse response) {
        String cacheControl = response.getHeader("Cache-Control");
        return cacheControl != null && cacheControl.toLowerCase(Locale.ROOT).contains("no-store");
    }

    private static void replay(HttpServletResponse response, Replay r) throws IOException {
        response.setStatus(r.status());
        response.setHeader(REPLAYED_HEADER, "true");
        if (r.contentType() != null) {
            response.setContentType(r.contentType());
        }
        if (r.location() != null) {
            response.setHeader("Location", r.location());
        }
        if (r.body() != null) {
            byte[] bytes = r.body().getBytes(StandardCharsets.UTF_8);
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
        }
    }
}
