package io.aetheris.gateway;

import reactor.core.publisher.Mono;

/**
 * Reads an account's access-token "not before" cutoff (epoch seconds) written
 * by Identity on logout and refresh-token reuse. Empty means no cutoff.
 * Implementations must be nonblocking.
 */
public interface SessionCutoffLookup {
    Mono<Long> notBefore(long accountId);
}
