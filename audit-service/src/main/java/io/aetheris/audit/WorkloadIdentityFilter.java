package io.aetheris.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/**
 * Stage C of the internal mTLS plan: when explicitly enabled, every request must carry the
 * verified Gateway workload certificate. A valid user JWT alone is not enough.
 *
 * <p>This is a copy of the Identity policy (RuntimeExchangeGatewayWorkloadPolicy) and of the
 * Identity WorkloadIdentityFilter. The service modules share no library, so the copies are
 * kept identical on purpose, as with the JWT hardening. It is meaningful only when the TLS
 * connector itself validates client certificate chains against a restricted CA
 * ({@code server.ssl.client-auth=need}); the constructor refuses to start otherwise. It never
 * reads X-Forwarded-Client-Cert or any other caller-controlled header.
 *
 * <p>Off by default. The denial is a bare 403 and reflects nothing about the certificate.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class WorkloadIdentityFilter extends OncePerRequestFilter {
    static final String PEER_CERTIFICATE_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";
    static final String CLIENT_AUTH_EKU = "1.3.6.1.5.5.7.3.2";
    private final boolean enabled;
    private final String expectedSpiffeId;

    public WorkloadIdentityFilter(
        @Value("${aetheris.workload.gateway-mtls-required:false}") boolean enabled,
        @Value("${aetheris.workload.gateway-spiffe-id:}") String expectedSpiffeId,
        @Value("${server.ssl.enabled:false}") boolean tlsEnabled,
        @Value("${server.ssl.client-auth:}") String clientAuth,
        @Value("${server.ssl.trust-store:}") String trustStore,
        @Value("${server.ssl.bundle:}") String sslBundle) {
        this.enabled = enabled;
        this.expectedSpiffeId = expectedSpiffeId;
        boolean spiffeSupplied = expectedSpiffeId != null && !expectedSpiffeId.isEmpty();
        if (!enabled) {
            if (spiffeSupplied) {
                throw new IllegalStateException("Incomplete Gateway workload configuration");
            }
            return;
        }
        if (!tlsEnabled || !"need".equals(clientAuth)
                || !(nonBlank(trustStore) || nonBlank(sslBundle))
                || !validSpiffeId(expectedSpiffeId)) {
            throw new IllegalStateException(
                "Workload enforcement requires explicit TLS mutual-auth and a pinned Gateway SPIFFE ID");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!permits(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }

    boolean permits(HttpServletRequest request) {
        if (!enabled || request == null || !request.isSecure()
                || !"https".equalsIgnoreCase(request.getScheme())) {
            return false;
        }
        Object raw = request.getAttribute(PEER_CERTIFICATE_ATTRIBUTE);
        if (!(raw instanceof X509Certificate[] certificates)
                || certificates.length == 0 || certificates[0] == null) {
            return false;
        }
        X509Certificate peer = certificates[0];
        try {
            peer.checkValidity(new Date());
            if (peer.getBasicConstraints() >= 0) return false;
            boolean[] keyUsage = peer.getKeyUsage();
            if (keyUsage == null || keyUsage.length == 0 || !keyUsage[0]) return false;
            List<String> eku = peer.getExtendedKeyUsage();
            if (eku == null || !eku.contains(CLIENT_AUTH_EKU)) return false;
            Collection<List<?>> names = peer.getSubjectAlternativeNames();
            if (names == null || names.size() != 1) return false;
            List<?> only = names.iterator().next();
            return only != null && only.size() == 2
                && Objects.equals(only.get(0), Integer.valueOf(6))
                && expectedSpiffeId.equals(only.get(1));
        } catch (CertificateException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.isBlank() && value.equals(value.strip());
    }

    static boolean validSpiffeId(String value) {
        return value != null && value.length() <= 250
            && value.matches(
                "spiffe://[a-z0-9]([a-z0-9.-]{0,125}[a-z0-9])?/ns/[a-z0-9]([-a-z0-9]*[a-z0-9])?/sa/[a-z0-9]([-a-z0-9]*[a-z0-9])?");
    }
}
