package io.aetheris.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Stage C of the internal mTLS plan: with the user-audit-mtls profile active, the User and
 * Audit routes must use https, for the same reason as {@link IdentityMtlsProfileGuard}.
 */
@Component
@Profile("user-audit-mtls")
class UserAuditMtlsProfileGuard {

    UserAuditMtlsProfileGuard(@Value("${aetheris.user-uri:}") String userUri,
                              @Value("${aetheris.audit-uri:}") String auditUri) {
        IdentityMtlsProfileGuard.requireHttps(userUri);
        IdentityMtlsProfileGuard.requireHttps(auditUri);
    }
}
