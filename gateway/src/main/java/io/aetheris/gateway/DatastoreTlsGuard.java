package io.aetheris.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Stage D of the internal mTLS plan: with the datastore-tls profile active the Gateway refuses
 * to start unless Redis is reached over TLS. The session-cutoff lookup and the rate limiter both
 * use it, so a silent plaintext fallback would leave them unprotected.
 */
@Component
@Profile("datastore-tls")
class DatastoreTlsGuard {

    DatastoreTlsGuard(@Value("${spring.data.redis.ssl.enabled:false}") boolean redisTls) {
        requireRedisTls(redisTls);
    }

    static void requireRedisTls(boolean redisTls) {
        if (!redisTls) {
            throw new IllegalStateException("The datastore-tls profile requires Redis TLS to be enabled");
        }
    }
}
