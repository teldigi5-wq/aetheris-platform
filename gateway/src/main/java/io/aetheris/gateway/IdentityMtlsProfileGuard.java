package io.aetheris.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Stage A/B of the internal mTLS plan: with the identity-mtls profile active, the Identity
 * routes must use https. A client certificate configured next to a plain-HTTP route would look
 * protected and protect nothing, so the Gateway refuses to start instead.
 */
@Component
@Profile("identity-mtls")
class IdentityMtlsProfileGuard {

    IdentityMtlsProfileGuard(@Value("${aetheris.identity-uri:}") String identityUri) {
        requireHttps(identityUri);
    }

    static void requireHttps(String identityUri) {
        URI uri;
        try {
            uri = new URI(identityUri == null ? "" : identityUri.trim());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("The identity-mtls profile requires a valid https Identity URI");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalStateException(
                "The identity-mtls profile requires AETHERIS_IDENTITY_URI to be an https:// URI");
        }
    }
}
