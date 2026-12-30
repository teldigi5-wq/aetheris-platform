package io.aetheris.gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdentityMtlsProfileGuardTest {

    @Test
    void httpsIdentityUriIsAccepted() {
        assertDoesNotThrow(() -> IdentityMtlsProfileGuard.requireHttps("https://identity-service:8082"));
    }

    @Test
    void plainHttpBlankMissingHostAndMalformedUrisAreRefused() {
        for (String bad : new String[] {"http://identity-service:8082", "", "   ", null, "https://", "identity-service:8082",
            "https://bad host"}) {
            assertThrows(IllegalStateException.class, () -> IdentityMtlsProfileGuard.requireHttps(bad), String.valueOf(bad));
        }
    }
}
