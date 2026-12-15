package io.aetheris.audit.security;

import io.aetheris.audit.AuditEventStore;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.crypto.SecretKey;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots actual Audit service on random loopback port using test-only H2,
 * with all AMQP listeners off and mocked store (no persistence access).
 * Tests registered HTTP authorization rather than only isolated MockMvc.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
  // Inline test properties outrank OS env vars: CI exports a random
  // AETHERIS_JWT_SECRET, which must not replace this test-only key.
  properties = {"aetheris.jwt.mode=hmac",
                "aetheris.jwt.secret=test-only-direct-backend-auth-hmac-secret-at-least-32-bytes"})
class DirectApiLiveHttpTest {
  private static final String TEST_KEY =
      "test-only-direct-backend-auth-hmac-secret-at-least-32-bytes";
  private static final SecretKey KEY =
      Keys.hmacShaKeyFor(TEST_KEY.getBytes(StandardCharsets.UTF_8));
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(5)).build();

  @Value("${local.server.port}")
  private int port;
  @MockitoBean
  private AuditEventStore store;
  // No Redis in unit-level HTTP tests; the cutoff lookup has its own tests.
  @MockitoBean
  private SessionCutoffLookup cutoffs;

  private String bearer(String role, List<String> scopes, Object uid, Instant expiry) {
    return "Bearer "+Jwts.builder()
      .issuer(DirectApiJwtFilter.DEFAULT_ISSUER)
      .audience().add(DirectApiJwtFilter.DEFAULT_AUDIENCE).and()
      .subject("http-check@example.invalid").claim("uid",uid)
      .claim("role",role).claim("scopes",scopes)
      .issuedAt(Date.from(Instant.now().minusSeconds(5)))
      .expiration(Date.from(expiry)).signWith(KEY).compact();
  }
  private HttpRequest.Builder to(String path) {
    assertTrue(port>0);
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
      .timeout(Duration.ofSeconds(8));
  }
  private int code(HttpRequest req) throws Exception {
    return http.send(req,HttpResponse.BodyHandlers.ofString()).statusCode();
  }

  @Test
  void actualHttpAnonymousAndForgedGatewayHeadersFail() throws Exception {
    assertEquals(401,code(to("/api/events").GET().build()));
    assertEquals(401,code(to("/api/events")
      .header("X-Aetheris-User-Role","ADMIN")
      .header("X-Aetheris-Scopes","services:read").GET().build()));
  }

  @Test
  void actualHttpEnforcesAdministrativeRoleAndExactAuditScope() throws Exception {
    assertEquals(401,code(to("/api/events")
      .header("Authorization","Bearer fake.unsigned.token").GET().build()));
    assertEquals(403,code(to("/api/events").header("Authorization",
      bearer("API_CONSUMER",List.of("services:read"),42L,Instant.now().plusSeconds(120))).GET().build()));
    assertEquals(403,code(to("/api/events").header("Authorization",
      bearer("ADMIN",List.of("users:read"),42L,Instant.now().plusSeconds(120))).GET().build()));
    assertEquals(200,code(to("/api/events").header("Authorization",
      bearer("ADMIN",List.of("services:read"),42L,Instant.now().plusSeconds(120))).GET().build()));
  }

  @Test
  void actualHttpRejectsExpiredOrFractionalIdentityTokens() throws Exception {
    assertEquals(401,code(to("/api/events").header("Authorization",
      bearer("ADMIN",List.of("services:read"),42L,Instant.now().minusSeconds(10))).GET().build()));
    assertEquals(401,code(to("/api/events").header("Authorization",
      bearer("ADMIN",List.of("services:read"),42.5d,Instant.now().plusSeconds(120))).GET().build()));
  }

  @Test
  void actualHttpRejectsWriteWithoutSignedAdministrativeWriteScope() throws Exception {
    assertEquals(401,code(to("/api/events").POST(HttpRequest.BodyPublishers.noBody()).build()));
    assertEquals(403,code(to("/api/events").header("Authorization",
      bearer("ADMIN",List.of("services:read"),42L,Instant.now().plusSeconds(120)))
      .POST(HttpRequest.BodyPublishers.noBody()).build()));
  }

  /**
   * Bypass proof: the filter must cover every request the servlet container and Spring MVC
   * route to /api, whatever its raw spelling. Percent-encoded prefixes and matrix (;)
   * parameters are decoded or stripped before handler mapping; none may reach the
   * controller unauthenticated (never 2xx/3xx, business service never invoked).
   */
  @Test
  void realHttpEncodedOrMatrixApiPathsCannotBypassAuthentication() throws Exception {
    for (String path : List.of(
        "/%61pi/events", "/%61%70%69/events", "/api;v=1/events", "/api/events;v=1",
        "/%61pi;v=1/events", "/api;jsessionid=x/events", "/API/events", "//api/events")) {
      int status = code(to(path).GET().build());
      assertTrue(status == 400 || status == 401 || status == 403 || status == 404,
          "unauthenticated " + path + " escaped the JWT filter with HTTP " + status);
    }
    org.mockito.Mockito.verifyNoInteractions(store);
  }
}
