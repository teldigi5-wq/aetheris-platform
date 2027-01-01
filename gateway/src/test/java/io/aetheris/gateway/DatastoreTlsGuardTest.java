package io.aetheris.gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DatastoreTlsGuardTest {

    @Test
    void redisTlsIsAcceptedAndPlaintextIsRefused() {
        assertDoesNotThrow(() -> DatastoreTlsGuard.requireRedisTls(true));
        assertThrows(IllegalStateException.class, () -> DatastoreTlsGuard.requireRedisTls(false));
    }
}
