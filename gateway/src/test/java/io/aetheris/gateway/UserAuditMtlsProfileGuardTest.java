package io.aetheris.gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserAuditMtlsProfileGuardTest {

    @Test
    void bothHttpsUrisAreAccepted() {
        assertDoesNotThrow(() -> new UserAuditMtlsProfileGuard("https://user-service:8081", "https://audit-service:8083"));
    }

    @Test
    void aPlainHttpBlankOrMissingUriForEitherServiceIsRefused() {
        assertThrows(IllegalStateException.class,
            () -> new UserAuditMtlsProfileGuard("http://user-service:8081", "https://audit-service:8083"));
        assertThrows(IllegalStateException.class,
            () -> new UserAuditMtlsProfileGuard("https://user-service:8081", "http://audit-service:8083"));
        assertThrows(IllegalStateException.class, () -> new UserAuditMtlsProfileGuard("", "https://audit-service:8083"));
        assertThrows(IllegalStateException.class, () -> new UserAuditMtlsProfileGuard("https://user-service:8081", null));
    }
}
