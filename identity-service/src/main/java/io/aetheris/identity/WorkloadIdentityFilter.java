package io.aetheris.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Stage A of the internal mTLS plan: when explicitly enabled, every request to the identity
 * service must carry a verified Gateway workload certificate, not only the runtime-exchange
 * routes.
 *
 * <p>Off by default, so existing Compose and Helm deployments are unchanged. Enabling it without
 * the Gateway workload policy (TLS on, client certificates required, expected SPIFFE ID) is a
 * startup error: a filter that silently permits everything would be worse than none.
 *
 * <p>It runs ahead of every other filter and denies with a bare 403. Neither the denial reason
 * nor any certificate detail is reflected to the caller.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "aetheris.runtime-exchange.enforce-gateway-workload-on-all-requests",
    havingValue = "true")
public class WorkloadIdentityFilter extends OncePerRequestFilter {

    private final RuntimeExchangeGatewayWorkloadPolicy policy;

    public WorkloadIdentityFilter(RuntimeExchangeGatewayWorkloadPolicy policy) {
        if (!policy.isEnabled()) {
            throw new IllegalStateException(
                "Workload enforcement requires the Gateway workload policy to be enabled "
                    + "(aetheris.runtime-exchange.gateway-mtls-required=true)");
        }
        this.policy = policy;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!policy.permits(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }
}
