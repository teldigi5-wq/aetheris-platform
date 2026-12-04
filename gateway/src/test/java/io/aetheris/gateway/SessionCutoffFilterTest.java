package io.aetheris.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionCutoffFilterTest {
    private static MockServerWebExchange verified(String uid, Long iat) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users"));
        if (uid != null) exchange.getAttributes().put(JwtAuthenticationFilter.VERIFIED_USER_ID_ATTRIBUTE, uid);
        if (iat != null) exchange.getAttributes().put(JwtAuthenticationFilter.VERIFIED_ISSUED_AT_ATTRIBUTE, iat);
        return exchange;
    }

    private static boolean run(SessionCutoffLookup lookup, MockServerWebExchange exchange) {
        AtomicBoolean forwarded = new AtomicBoolean();
        GatewayFilterChain chain = ex -> { forwarded.set(true); return Mono.empty(); };
        new SessionCutoffFilter(lookup).filter(exchange, chain).block(Duration.ofSeconds(2));
        return forwarded.get();
    }

    @Test
    void tokenIssuedBeforeCutoffIsRejected() {
        var exchange = verified("42", 1_000L);
        assertFalse(run(id -> Mono.just(1_001L), exchange));
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        assertEquals("no-store", exchange.getResponse().getHeaders().getCacheControl());
    }

    @Test
    void tokenIssuedAtOrAfterCutoffOrWithoutCutoffIsForwarded() {
        assertTrue(run(id -> Mono.just(1_000L), verified("42", 1_000L)));
        assertTrue(run(id -> Mono.empty(), verified("42", 1_000L)));
    }

    @Test
    void lookupUsesTheVerifiedAccount() {
        assertTrue(run(id -> id == 7L ? Mono.empty() : Mono.just(Long.MAX_VALUE), verified("7", 1_000L)));
    }

    @Test
    void lookupErrorTimeoutOrMalformedValueFailsClosed() {
        for (SessionCutoffLookup broken : new SessionCutoffLookup[] {
                id -> Mono.error(new IllegalStateException("redis down")),
                id -> Mono.never(),
                id -> { throw new IllegalStateException("synchronous throw"); },
                id -> Mono.fromCallable(() -> Long.parseLong("not-a-number"))}) {
            var exchange = verified("42", 1_000L);
            assertFalse(run(broken, exchange));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        }
    }

    @Test
    void publicRoutesWithoutAVerifiedAccountSkipTheLookup() {
        assertTrue(run(id -> { throw new AssertionError("lookup must not run"); }, verified(null, null)));
    }

    @Test
    void downstreamErrorsAreNotTurnedInto503() {
        var exchange = verified("42", 1_000L);
        GatewayFilterChain failing = ex -> Mono.error(new IllegalArgumentException("downstream"));
        Mono<Void> result = new SessionCutoffFilter(id -> Mono.empty()).filter(exchange, failing);
        try {
            result.block(Duration.ofSeconds(2));
            throw new AssertionError("downstream error swallowed");
        } catch (IllegalArgumentException expected) {
            assertEquals("downstream", expected.getMessage());
        }
    }
}
