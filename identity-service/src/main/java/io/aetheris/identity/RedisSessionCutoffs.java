package io.aetheris.identity;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Redis-backed {@link SessionCutoffs}. Key {@code aetheris:auth:not-before:<uid>}
 * holds the first epoch second whose tokens are still valid; the Gateway
 * rejects tokens with a signed {@code iat} below it. The key lives slightly
 * longer than the 3600-second access-token ceiling, after which every older
 * token has expired anyway, so Redis needs no durability for correctness.
 */
@Component
public class RedisSessionCutoffs implements SessionCutoffs {
    public static final String KEY_PREFIX = "aetheris:auth:not-before:";
    static final Duration TTL = Duration.ofSeconds(JwtService.MAX_ACCESS_TOKEN_LIFETIME_SECONDS + 120);

    private final StringRedisTemplate redis;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public RedisSessionCutoffs(StringRedisTemplate redis) {
        this(redis, Clock.systemUTC());
    }

    RedisSessionCutoffs(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @Override
    public void revokeIssuedBefore(long accountId) {
        if (accountId <= 0) {
            throw new IllegalArgumentException("account id must be positive");
        }
        // iat has one-second precision: tokens issued during this second are
        // revoked too (the next whole second is the first valid one).
        long notBefore = clock.instant().getEpochSecond() + 1;
        redis.opsForValue().set(KEY_PREFIX + accountId, Long.toString(notBefore), TTL);
    }
}
