package io.aetheris.audit.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Instant logout on the DIRECT port (tenancy follow-up to #487). The same
 * per-account not-before cutoff the Gateway enforces must also stop a revoked
 * access token from using this service without the Gateway. Real servlet filter,
 * injected lookup; fail closed; no cache; only verified tokens cost a lookup.
 */
class DirectApiSessionCutoffTest {
    // Random per run: a committed signing-secret literal would be a published value.
    private static final String SECRET = randomSecret(32);
    private static final Instant NOW = Instant.parse("2026-12-15T08:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant ISSUED = NOW.minusSeconds(60);

    private static String randomSecret(int length) {
        byte[] bytes = new byte[length];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).substring(0, length);
    }

    private MockMvc mvc(SessionCutoffLookup lookup) {
        DirectApiJwtFilter filter = new DirectApiJwtFilter(SECRET,
            DirectApiJwtFilter.DEFAULT_ISSUER, DirectApiJwtFilter.DEFAULT_AUDIENCE,
            "hmac", "", "", "", "", "", lookup, CLOCK);
        return MockMvcBuilders.standaloneSetup(new io.aetheris.audit.AuditController(org.mockito.Mockito.mock(io.aetheris.audit.AuditEventStore.class)))
            .addFilters(filter).build();
    }

    private String token(String scope, Instant issuedAt, Instant expires, String secret) {
        return Jwts.builder()
            .issuer(DirectApiJwtFilter.DEFAULT_ISSUER).audience().add(DirectApiJwtFilter.DEFAULT_AUDIENCE).and()
            .subject("synthetic-cutoff@example.invalid")
            .claim("uid", 42L).claim("role", "ADMIN").claim("scopes", List.of(scope))
            .issuedAt(Date.from(issuedAt)).expiration(Date.from(expires))
            .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }

    private String good() {
        return token("services:read", ISSUED, NOW.plusSeconds(600), SECRET);
    }

    @Test
    void tokenIssuedBeforeTheCutoffIsRevokedOnTheDirectPort() throws Exception {
        MockMvc mvc = mvc(uid -> ISSUED.getEpochSecond() + 1);
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenIssuedAtOrAfterTheCutoffStillWorks() throws Exception {
        mvc(uid -> ISSUED.getEpochSecond()).perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isOk());
        mvc(uid -> ISSUED.getEpochSecond() - 100).perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isOk());
    }

    @Test
    void noCutoffMeansAllowed() throws Exception {
        mvc(uid -> 0L).perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isOk());
    }

    @Test
    void lookupFailureFailsClosedWithServiceUnavailable() throws Exception {
        mvc(uid -> { throw new java.io.IOException("test-only redis unreachable"); })
            .perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isServiceUnavailable());
        mvc(uid -> { throw new IllegalStateException("test-only malformed cutoff"); })
            .perform(get("/api/events").header("Authorization", "Bearer " + good()))
            .andExpect(status().isServiceUnavailable());
    }

    @Test
    void lookupReceivesTheVerifiedAccountOnceAndIsNeverCached() throws Exception {
        AtomicLong seen = new AtomicLong();
        AtomicInteger calls = new AtomicInteger();
        MockMvc mvc = mvc(uid -> { seen.set(uid); calls.incrementAndGet(); return 0L; });
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + good())).andExpect(status().isOk());
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + good())).andExpect(status().isOk());
        assertEquals(42L, seen.get());
        assertEquals(2, calls.get(), "one lookup per request, no cached allow decision");
    }

    @Test
    void unverifiedRequestsNeverCostALookup() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        MockMvc mvc = mvc(uid -> { calls.incrementAndGet(); return 0L; });
        mvc.perform(get("/api/events")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/events").header("Authorization", "Bearer not-a-token")).andExpect(status().isUnauthorized());
        String forged = token("services:read", ISSUED, NOW.plusSeconds(600), randomSecret(32));
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + forged)).andExpect(status().isUnauthorized());
        String expired = token("services:read", NOW.minusSeconds(900), NOW.minusSeconds(300), SECRET);
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + expired)).andExpect(status().isUnauthorized());
        mvc.perform(get("/not-the-api")).andExpect(status().isNotFound());
        assertEquals(0, calls.get(), "Redis is only consulted for signature-verified tokens");
    }

    @Test
    void revokedTokenIsUnauthorizedEvenWhenItsScopeIsInsufficient() throws Exception {
        // Same order as the Gateway: revocation is decided as soon as the token is verified.
        MockMvc mvc = mvc(uid -> ISSUED.getEpochSecond() + 1);
        String wrongScope = token("services:other", ISSUED, NOW.plusSeconds(600), SECRET);
        mvc.perform(get("/api/events").header("Authorization", "Bearer " + wrongScope))
            .andExpect(status().isUnauthorized());
    }
}
