package io.aetheris.gateway;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Reactive Redis {@link SessionCutoffLookup}; key format shared with Identity. */
@Component
public class RedisSessionCutoffLookup implements SessionCutoffLookup {
    static final String KEY_PREFIX = "aetheris:auth:not-before:";

    private final ReactiveStringRedisTemplate redis;

    public RedisSessionCutoffLookup(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Mono<Long> notBefore(long accountId) {
        // A malformed stored value surfaces as an error, which the filter denies.
        return redis.opsForValue().get(KEY_PREFIX + accountId).map(Long::parseLong);
    }
}
