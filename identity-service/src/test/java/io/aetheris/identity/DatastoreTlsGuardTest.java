package io.aetheris.identity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatastoreTlsGuardTest {
    private static final String GOOD =
        "jdbc:postgresql://db:5432/app?sslmode=verify-full&sslrootcert=/run/ca.crt";

    @Test
    void verifiedPostgresAndRedisTlsAreAccepted() {
        assertDoesNotThrow(() -> DatastoreTlsGuard.requireTls(GOOD, true));
        assertDoesNotThrow(() -> DatastoreTlsGuard.requireTls(
            "jdbc:postgresql://db/app?ApplicationName=x&SSLMODE=VERIFY-FULL&sslrootcert=/ca.pem", true));
    }

    @Test
    void redisWithoutTlsIsRefused() {
        assertThrows(IllegalStateException.class, () -> DatastoreTlsGuard.requireTls(GOOD, false));
    }

    @Test
    void weakMissingOrAmbiguousPostgresSettingsAreRefused() {
        for (String bad : new String[] {
            null, "", "jdbc:postgresql://db/app",
            "jdbc:postgresql://db/app?sslmode=require&sslrootcert=/ca.crt",
            "jdbc:postgresql://db/app?sslmode=verify-ca&sslrootcert=/ca.crt",
            "jdbc:postgresql://db/app?sslmode=disable",
            "jdbc:postgresql://db/app?sslmode=verify-full",
            "jdbc:postgresql://db/app?sslmode=verify-full&sslrootcert=",
            "jdbc:postgresql://db/app?sslmode=disable&sslmode=verify-full&sslrootcert=/ca.crt",
            "jdbc:mysql://db/app?sslmode=verify-full&sslrootcert=/ca.crt"}) {
            assertFalse(DatastoreTlsGuard.postgresUrlIsVerified(bad), String.valueOf(bad));
            assertThrows(IllegalStateException.class, () -> DatastoreTlsGuard.requireTls(bad, true));
        }
        assertTrue(DatastoreTlsGuard.postgresUrlIsVerified(GOOD));
    }
}
