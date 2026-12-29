package io.aetheris.identity;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Internal mTLS plan, Stage A. Boots the REAL Identity Spring Boot application
 * (not a minimal test connector) against a disposable PostgreSQL 16 with
 * client-auth=need, a restricted synthetic CA and the exact Gateway SPIFFE
 * identity, then probes a real route over real TLS sockets.
 *
 * Opt-in only: it runs when the disposable fixture is supplied, as the Stage A
 * workflow does. The default profile keeps serving plain HTTP, and the last case
 * proves that. No production certificate, token or database is involved.
 */
class RealIdentityApplicationMutualTlsTest {
    private static final String GATEWAY_SPIFFE = "spiffe://aetheris.test/ns/security/sa/gateway";
    private static final String PROBE = "/actuator/info";
    private static final String ENFORCE_ALL =
        "aetheris.runtime-exchange.enforce-gateway-workload-on-all-requests";

    private static Path fixture;
    private static String password;
    private static ConfigurableApplicationContext tlsApp;

    @BeforeAll
    static void bootRealIdentityWithClientCertificatesRequired() throws Exception {
        String dir = System.getProperty("aetheris.identity.tls.fixture", "");
        if ("yes".equals(System.getenv("AETHERIS_IDENTITY_APP_TLS_LAB_MUST_RUN"))) {
            assertFalse(dir.isBlank(), "Mandatory Stage A fixture is absent");
        }
        assumeTrue(!dir.isBlank(), "Stage A only executes in the disposable opt-in workflow");
        fixture = Path.of(dir).toAbsolutePath().normalize();
        assertTrue(Files.isDirectory(fixture));
        assertEquals("ONLY_DISPOSABLE_STAGE_A_CERTIFICATES",
            System.getenv("AETHERIS_IDENTITY_TLS_LAB_DISPOSABLE_MARKER"));
        password = System.getenv("AETHERIS_IDENTITY_TLS_LAB_PASSWORD");
        assertNotNull(password);
        assertFalse(password.isBlank());
        for (String name : new String[]{"backend.p12", "ca-trust.p12", "gateway.p12",
                "wrong-client.p12", "untrusted-client.p12"}) {
            assertTrue(Files.isRegularFile(fixture.resolve(name)), name);
        }
        List<String> properties = commonProperties();
        properties.addAll(tlsProperties());
        properties.add(ENFORCE_ALL + "=true");
        tlsApp = new SpringApplicationBuilder(AetherisIdentityServiceApplication.class)
            .run(arguments(properties));
    }

    @AfterAll
    static void closeApplication() {
        if (tlsApp != null) tlsApp.close();
    }

    /**
     * Command-line arguments outrank application.yml. Builder "properties" are only
     * defaults and lose to the yml placeholders (an empty AETHERIS_JWT_SECRET, for one).
     */
    private static String[] arguments(List<String> properties) {
        return properties.stream().map(property -> "--" + property).toArray(String[]::new);
    }

    private static List<String> commonProperties() {
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        List<String> properties = new ArrayList<>();
        properties.add("server.port=0");
        properties.add("spring.main.banner-mode=off");
        properties.add("aetheris.jwt.secret=" + HexFormat.of().formatHex(random));
        properties.add("spring.data.redis.password=disposable-not-a-real-password");
        return properties;
    }

    private static List<String> tlsProperties() {
        List<String> properties = new ArrayList<>();
        properties.add("server.ssl.enabled=true");
        properties.add("server.ssl.key-store=file:" + fixture.resolve("backend.p12"));
        properties.add("server.ssl.key-store-password=" + password);
        properties.add("server.ssl.key-store-type=PKCS12");
        properties.add("server.ssl.trust-store=file:" + fixture.resolve("ca-trust.p12"));
        properties.add("server.ssl.trust-store-password=" + password);
        properties.add("server.ssl.trust-store-type=PKCS12");
        properties.add("server.ssl.client-auth=need");
        properties.add("aetheris.runtime-exchange.gateway-mtls-required=true");
        properties.add("aetheris.runtime-exchange.gateway-spiffe-id=" + GATEWAY_SPIFFE);
        return properties;
    }

    private static int port(ConfigurableApplicationContext context) {
        return Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
    }

    private static KeyStore keyStore(String file) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        try (InputStream source = Files.newInputStream(fixture.resolve(file))) {
            store.load(source, password.toCharArray());
        }
        return store;
    }

    private static SSLContext clientSslContext(String clientKeystore) throws Exception {
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keyStore("ca-trust.p12"));
        KeyManagerFactory key = null;
        if (clientKeystore != null) {
            key = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            key.init(keyStore(clientKeystore), password.toCharArray());
        }
        var tls = SSLContext.getInstance("TLS");
        tls.init(key == null ? null : key.getKeyManagers(), trust.getTrustManagers(), null);
        return tls;
    }

    private static int httpsStatus(String clientCertificate, boolean forwardedForgery) throws Exception {
        URL target = new URL("https://localhost:" + port(tlsApp) + PROBE);
        var request = (HttpsURLConnection) target.openConnection();
        request.setSSLSocketFactory(clientSslContext(clientCertificate).getSocketFactory());
        request.setConnectTimeout(7000);
        request.setReadTimeout(7000);
        request.setUseCaches(false);
        if (forwardedForgery) {
            request.setRequestProperty("X-Forwarded-Client-Cert", GATEWAY_SPIFFE);
            request.setRequestProperty("X-Aetheris-Gateway-Identity", GATEWAY_SPIFFE);
        }
        try {
            return request.getResponseCode();
        } finally {
            request.disconnect();
        }
    }

    @Test
    void trustedGatewayCertificateReachesARouteOfTheRealApplication() throws Exception {
        assertEquals(200, httpsStatus("gateway.p12", false));
    }

    @Test
    void missingClientCertificateIsRefusedAtTheHandshakeDespiteForgedHeaders() {
        assertThrows(IOException.class, () -> httpsStatus(null, true));
    }

    @Test
    void trustedCaWithTheWrongSpiffeIdIsForbiddenByThePolicyOnARealRoute() throws Exception {
        assertEquals(403, httpsStatus("wrong-client.p12", false));
    }

    @Test
    void certificateFromAnUnrelatedCaIsRefusedAtTheHandshake() {
        assertThrows(IOException.class, () -> httpsStatus("untrusted-client.p12", true));
    }

    @Test
    void enforcementWithoutTheWorkloadPolicyEnabledRefusesToStart() {
        List<String> properties = commonProperties();
        properties.add(ENFORCE_ALL + "=true");
        Throwable failure = assertThrows(Exception.class, () -> {
            new SpringApplicationBuilder(AetherisIdentityServiceApplication.class)
                .run(arguments(properties)).close();
        });
        StringBuilder chain = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            chain.append(cause.getMessage()).append(" | ");
        }
        assertTrue(chain.toString().contains("requires the Gateway workload policy"), chain.toString());
    }

    @Test
    void defaultStartupStillServesPlainHttpWithoutAnyCertificate() throws Exception {
        try (ConfigurableApplicationContext plain =
                 new SpringApplicationBuilder(AetherisIdentityServiceApplication.class)
                     .run(arguments(commonProperties()))) {
            var request = (HttpURLConnection) new URL("http://localhost:" + port(plain) + PROBE).openConnection();
            request.setConnectTimeout(7000);
            request.setReadTimeout(7000);
            try {
                assertEquals(200, request.getResponseCode());
            } finally {
                request.disconnect();
            }
        }
    }
}
