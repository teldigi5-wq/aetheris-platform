package io.aetheris.identity;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

/**
 * Identity is the ONLY proposed RS256 private-key holder. B59 is opt-in;
 * default hmac preserves the previously verified (but not deployed) flow.
 * Never publish PEM/PKCS8 values in logs, CI, API responses or source.
 */
@Service
public class JwtService {
    public static final String DEFAULT_ISSUER = "aetheris-identity";
    public static final String DEFAULT_AUDIENCE = "aetheris-api";
    // Match all API verifiers: issuer configuration cannot create overlong JWTs.
    public static final long MAX_ACCESS_TOKEN_LIFETIME_SECONDS = 3600L;
    private final SecretKey key;
    private final PrivateKey rsaPrivateKey;
    private final java.security.PublicKey rsaPublicKey;
    private final String rsaKid;
    private final String mode;
    private final String issuer;
    private final String audience;
    private final long expirationSeconds;

    @Autowired
    public JwtService(@Value("${aetheris.jwt.secret:}") String secret,
                      @Value("${aetheris.jwt.expiration-seconds:900}") long expirationSeconds,
                      @Value("${aetheris.jwt.issuer:aetheris-identity}") String issuer,
                      @Value("${aetheris.jwt.audience:aetheris-api}") String audience,
                      @Value("${aetheris.jwt.mode:hmac}") String mode,
                      @Value("${aetheris.jwt.rsa-private-key-pkcs8-base64:}") String privateKey,
                      @Value("${aetheris.jwt.kid:}") String kid) {
        if (issuer == null || issuer.isBlank() || audience == null || audience.isBlank()) {
            throw new IllegalArgumentException("JWT issuer and audience must be configured");
        }
        // Fail on misconfiguration before accepting a signing key or issuing tokens.
        // No production override: negative JWTs belong in isolated test fixtures.
        if (expirationSeconds < 1 || expirationSeconds > MAX_ACCESS_TOKEN_LIFETIME_SECONDS) {
            throw new IllegalArgumentException("JWT access-token lifetime must be 1..3600 seconds");
        }
        this.issuer = issuer;
        this.audience = audience;
        this.expirationSeconds = expirationSeconds;
        this.mode = mode;
        if ("hmac".equals(mode)) {
            if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32
                    || (privateKey != null && !privateKey.isBlank())
                    || (kid != null && !kid.isBlank())) {
                throw new IllegalArgumentException("Invalid HMAC JWT signer configuration");
            }
            // I7: also refuse published, blank-padded or repetitive secrets.
            JwtSecretPolicy.requireStrong(secret);
            this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
            this.rsaPrivateKey = null;
            this.rsaKid = null;
            this.rsaPublicKey = null;
        } else if ("rs256".equals(mode)) {
            if ((secret != null && !secret.isBlank()) || privateKey == null
                    || privateKey.isBlank() || privateKey.length() > 16384
                    || kid == null || !kid.matches("[a-z][a-z0-9-]{0,30}")) {
                throw new IllegalArgumentException("Invalid RS256 JWT signer configuration");
            }
            try {
                byte[] der = Base64.getDecoder().decode(privateKey);
                PrivateKey parsed = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(der));
                if (!(parsed instanceof RSAPrivateCrtKey rsa)
                        || rsa.getModulus().bitLength() < 3072) {
                    throw new IllegalArgumentException("RS256 private key must be RSA 3072-bit or stronger");
                }
                this.rsaPrivateKey = parsed;
                this.rsaPublicKey = KeyFactory.getInstance("RSA").generatePublic(
                    new java.security.spec.RSAPublicKeySpec(rsa.getModulus(), rsa.getPublicExponent()));
            } catch (Exception invalidKey) {
                // Never log errors containing source key material.
                throw new IllegalArgumentException("Invalid RSA private signing key");
            }
            this.rsaKid = kid;
            this.key = null;
        } else {
            throw new IllegalArgumentException("Unsupported JWT signing mode");
        }
    }

    // Previous tests and pre-production HMAC integrations use this strict legacy mode.
    public JwtService(String secret, long expirationSeconds, String issuer, String audience) {
        this(secret, expirationSeconds, issuer, audience, "hmac", "", "");
    }

    public JwtService(String secret, long expirationSeconds) {
        this(secret, expirationSeconds, DEFAULT_ISSUER, DEFAULT_AUDIENCE);
    }

    public String issue(IdentityAccount account) {
        return issue(account, null);
    }

    /**
     * Issues an access token; with an organization it also carries {@code org}
     * (active organization id) and {@code orgRole} (OWNER/ADMIN/MEMBER).
     */
    public String issue(IdentityAccount account, OrganizationService.ActiveOrganization organization) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .issuer(issuer)
                .audience().add(audience).and()
                .subject(account.getEmail())
                .claim("uid", account.getId())
                .claim("name", account.getName())
                .claim("role", account.getRole().name())
                .claim("scopes", account.getRole().scopes().stream().sorted().toList())
                .claims(organization == null ? java.util.Map.of() : java.util.Map.of(
                        "org", organization.id(), "orgRole", organization.role().name()))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirationSeconds)));
        if ("rs256".equals(mode)) {
            // Cryptographically signed token-instance provenance required by
            // Runtime's opt-in revocation-facts verifier. Each issue() call
            // receives a fresh unpredictable UUIDv4. This is NOT a durable
            // session registry or proof that a token has not been revoked.
            // Keep legacy HMAC issuance unchanged for compatibility.
            builder.id(UUID.randomUUID().toString());
            builder.header().keyId(rsaKid).and();
            return builder.signWith(rsaPrivateKey, Jwts.SIG.RS256).compact();
        }
        return builder.signWith(key).compact();
    }

    public long expirationSeconds() { return expirationSeconds; }

    /** A caller verified by Identity itself (for Identity's own protected APIs). */
    public record VerifiedCaller(long uid, java.util.Set<String> scopes) {
    }

    /**
     * Verifies an access token this Identity issued: signature with its own key
     * (HS256 secret, or the public half of the RS256 key plus exact kid),
     * exact issuer and single audience, lifetime within the ceiling, positive
     * integral uid and string scopes. Empty on any failure.
     */
    public java.util.Optional<VerifiedCaller> verify(String compactToken) {
        if (compactToken == null || compactToken.isBlank() || compactToken.length() > 8192 || !TOKEN_SHAPE.matcher(compactToken).matches()) {
            return java.util.Optional.empty();
        }
        try {
            var parser = Jwts.parser().requireIssuer(issuer).requireAudience(audience);
            if (key != null) {
                parser.verifyWith(key);
            } else {
                parser.verifyWith(rsaPublicKey);
            }
            var signed = parser.setCompressionCodecResolver(JwtService::rejectCompression).build().parseSignedClaims(compactToken);
            if (rsaPublicKey != null && (!"RS256".equals(signed.getHeader().getAlgorithm())
                    || !rsaKid.equals(signed.getHeader().getKeyId()))) {
                return java.util.Optional.empty();
            }
            var claims = signed.getPayload();
            Date issued = claims.getIssuedAt();
            Date expires = claims.getExpiration();
            if (!java.util.Set.of(audience).equals(claims.getAudience()) || issued == null || expires == null
                    || !expires.after(issued)
                    || expires.getTime() - issued.getTime() > MAX_ACCESS_TOKEN_LIFETIME_SECONDS * 1000L) {
                return java.util.Optional.empty();
            }
            Object uid = claims.get("uid");
            long verifiedUid = uid instanceof Integer i ? i.longValue() : uid instanceof Long l ? l : -1L;
            if (verifiedUid <= 0 || !(claims.get("scopes") instanceof java.util.Collection<?> raw)
                    || !raw.stream().allMatch(String.class::isInstance)) {
                return java.util.Optional.empty();
            }
            java.util.Set<String> scopes = raw.stream().map(String.class::cast)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return java.util.Optional.of(new VerifiedCaller(verifiedUid, scopes));
        } catch (RuntimeException invalid) {
            return java.util.Optional.empty();
        }
    }

    // The platform issues only compact, signed, uncompressed access tokens.
    // Reject five-part JWE before invoking JJWT (CVE-2026-142242).
    private static final java.util.regex.Pattern TOKEN_SHAPE =
        java.util.regex.Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    // JJWT 0.12.6's resolver replaces the default decompression algorithm locator.
    // No token may opt in to decompression. Do not return a compression codec.
    @SuppressWarnings("deprecation")
    private static io.jsonwebtoken.CompressionCodec rejectCompression(io.jsonwebtoken.Header header) {
        if (header.containsKey("zip") || header.containsKey("calg") || header.getCompressionAlgorithm() != null) {
            throw new io.jsonwebtoken.UnsupportedJwtException("JWT compression is not supported");
        }
        return null;
    }
}
