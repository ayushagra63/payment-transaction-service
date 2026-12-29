package io.github.ayushagra63.payments.auth;

import io.github.ayushagra63.payments.common.Problems;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Authenticates every {@code /v1} request with {@code Authorization: Bearer <api key>} and records which
 * merchant it acts for (read back through {@link CurrentMerchant}).
 *
 * <p>A missing, malformed, unknown or revoked key all get the same {@code 401}, so the response never tells
 * an attacker which keys exist.
 */
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final ApiKeyStore store;

    public ApiKeyAuthFilter(ApiKeyStore store) {
        this.store = store;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<String> merchantId = bearerToken(request.getHeader(HttpHeaders.AUTHORIZATION))
                .flatMap(key -> store.findActiveMerchant(ApiKeys.hash(key)));
        if (merchantId.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"payments\"");
            Problems.write(response, HttpStatus.UNAUTHORIZED, "unauthenticated",
                    "Send a valid API key as 'Authorization: Bearer <key>'");
            return;
        }
        request.setAttribute(CurrentMerchant.ATTRIBUTE, merchantId.get());
        chain.doFilter(request, response);
    }

    static Optional<String> bearerToken(String header) {
        if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return Optional.empty();
        }
        String token = header.substring(BEARER.length()).trim();
        if (token.isEmpty() || token.length() > ApiKeys.MAX_LENGTH) {
            return Optional.empty();
        }
        return Optional.of(token);
    }
}
