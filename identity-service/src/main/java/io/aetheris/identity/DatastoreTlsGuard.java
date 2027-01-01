package io.aetheris.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Stage D of the internal mTLS plan: with the datastore-tls profile active, the service refuses
 * to start unless PostgreSQL is reached with {@code sslmode=verify-full} and an explicit root
 * certificate, and Redis is reached over TLS. A profile that silently fell back to an
 * unverified or plaintext connection would look protected and protect nothing.
 *
 * <p>The guard reads the effective values, so an environment override that switches TLS off is
 * caught too. It never prints the URL: a JDBC URL can carry credentials.
 */
@Component
@Profile("datastore-tls")
class DatastoreTlsGuard {

    DatastoreTlsGuard(@Value("${spring.datasource.url:}") String jdbcUrl,
                      @Value("${spring.data.redis.ssl.enabled:false}") boolean redisTls) {
        requireTls(jdbcUrl, redisTls);
    }

    static void requireTls(String jdbcUrl, boolean redisTls) {
        if (!redisTls) {
            throw new IllegalStateException("The datastore-tls profile requires Redis TLS to be enabled");
        }
        if (!postgresUrlIsVerified(jdbcUrl)) {
            throw new IllegalStateException(
                "The datastore-tls profile requires a PostgreSQL URL with sslmode=verify-full and sslrootcert");
        }
    }

    static boolean postgresUrlIsVerified(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql:")) {
            return false;
        }
        int query = jdbcUrl.indexOf('?');
        if (query < 0) {
            return false;
        }
        int sslModes = 0;
        boolean verifyFull = false;
        boolean rootCertificate = false;
        for (String pair : jdbcUrl.substring(query + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq).toLowerCase(Locale.ROOT);
            String value = pair.substring(eq + 1);
            if (key.equals("sslmode")) {
                sslModes++;
                verifyFull = value.equalsIgnoreCase("verify-full");
            } else if (key.equals("sslrootcert") && !value.isBlank()) {
                rootCertificate = true;
            }
        }
        return sslModes == 1 && verifyFull && rootCertificate;
    }
}
