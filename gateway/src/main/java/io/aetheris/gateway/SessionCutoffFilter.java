package io.aetheris.gateway;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Instant logout at the Gateway (owner-approved practical revocation,
 * 2026-12-04). Runs right after {@link JwtAuthenticationFilter} has verified
 * the token, and rejects it when its signed {@code iat} is before the
 * account's cutoff (set by Identity on logout or refresh-token reuse).
 *
 * Follows the B62-G6 seam's safety rules without enabling that test-only
 * seam: nonblocking, bounded by a 200 ms timeout, no cached allow decision,
 * and fail closed: a lookup error or timeout denies with 503.
 */
@Component
public class SessionCutoffFilter implements GlobalFilter, Ordered {
    static final Duration LOOKUP_TIMEOUT = Duration.ofMillis(200);
    private static final byte[] REVOKED = body("Unauthorized", "Session revoked");
    private static final byte[] UNAVAILABLE = body("Service Unavailable", "Session state unavailable");

    private enum Decision { ALLOW, REVOKED, UNAVAILABLE }

    private final SessionCutoffLookup lookup;

    public SessionCutoffFilter(SessionCutoffLookup lookup) {
        this.lookup = lookup;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String uid = exchange.getAttribute(JwtAuthenticationFilter.VERIFIED_USER_ID_ATTRIBUTE);
        Long issuedAt = exchange.getAttribute(JwtAuthenticationFilter.VERIFIED_ISSUED_AT_ATTRIBUTE);
        if (uid == null || issuedAt == null) {
            return chain.filter(exchange); // public route: no verified account
        }
        long accountId;
        try {
            accountId = Long.parseLong(uid);
        } catch (NumberFormatException invalid) {
            return deny(exchange, HttpStatus.UNAUTHORIZED, REVOKED);
        }
        // Only the lookup is guarded; errors from downstream filters are not swallowed.
        Mono<Decision> decision = Mono.defer(() -> lookup.notBefore(accountId))
            .timeout(LOOKUP_TIMEOUT)
            .map(cutoff -> issuedAt < cutoff ? Decision.REVOKED : Decision.ALLOW)
            .defaultIfEmpty(Decision.ALLOW)
            .onErrorReturn(Decision.UNAVAILABLE);
        return decision.flatMap(result -> switch (result) {
            case ALLOW -> chain.filter(exchange);
            case REVOKED -> deny(exchange, HttpStatus.UNAUTHORIZED, REVOKED);
            case UNAVAILABLE -> deny(exchange, HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
        });
    }

    private static Mono<Void> deny(ServerWebExchange exchange, HttpStatus status, byte[] body) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setCacheControl("no-store");
        DataBuffer buffer = response.bufferFactory().wrap(body);
        return response.writeWith(Mono.just(buffer));
    }

    private static byte[] body(String error, String message) {
        return ("{\"error\":\"" + error + "\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public int getOrder() {
        return -99; // immediately after JwtAuthenticationFilter (-100)
    }
}
