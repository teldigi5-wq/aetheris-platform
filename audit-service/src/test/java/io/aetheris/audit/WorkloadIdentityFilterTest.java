package io.aetheris.audit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkloadIdentityFilterTest {
    private static final String GATEWAY = "spiffe://aetheris.test/ns/security/sa/gateway";

    private static WorkloadIdentityFilter enabled() {
        return new WorkloadIdentityFilter(true, GATEWAY, true, "need", "file:/trust.p12", "");
    }

    @Test
    void disabledByDefaultAndPassesEverythingThrough() throws Exception {
        WorkloadIdentityFilter filter = new WorkloadIdentityFilter(false, "", false, "", "", "");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/x"), response, chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.getRequest() != null, "the request must reach the rest of the chain");
    }

    @Test
    void aSpiffeIdWithoutTheSwitchIsAnIncompleteConfiguration() {
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(false, GATEWAY, false, "", "", ""));
    }

    @Test
    void enablingItWithoutClientAuthTrustStoreOrAValidSpiffeIdRefusesToStart() {
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(true, GATEWAY, false, "need", "file:/t", ""));
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(true, GATEWAY, true, "want", "file:/t", ""));
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(true, GATEWAY, true, "need", "", ""));
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(true, "not-a-spiffe-id", true, "need", "file:/t", ""));
        assertThrows(IllegalStateException.class,
            () -> new WorkloadIdentityFilter(true, "", true, "need", "file:/t", ""));
    }

    @Test
    void anInsecureOrCertificateLessRequestIsForbiddenAndNeverReachesTheChain() throws Exception {
        WorkloadIdentityFilter filter = enabled();
        MockHttpServletRequest plain = new MockHttpServletRequest("GET", "/api/x");
        plain.addHeader("X-Forwarded-Client-Cert", "URI=" + GATEWAY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(plain, response, chain);
        assertEquals(403, response.getStatus());
        assertNull(chain.getRequest(), "a refused request must not reach the chain");

        MockHttpServletRequest secureWithoutCertificate = new MockHttpServletRequest("GET", "/api/x");
        secureWithoutCertificate.setSecure(true);
        secureWithoutCertificate.setScheme("https");
        assertFalse(filter.permits(secureWithoutCertificate));
    }

    @Test
    void validSpiffeIdShapeIsStrict() {
        assertTrue(WorkloadIdentityFilter.validSpiffeId(GATEWAY));
        assertFalse(WorkloadIdentityFilter.validSpiffeId("spiffe://aetheris.test/ns/security"));
        assertFalse(WorkloadIdentityFilter.validSpiffeId("https://aetheris.test/ns/a/sa/b"));
        assertFalse(WorkloadIdentityFilter.validSpiffeId(null));
    }
}
