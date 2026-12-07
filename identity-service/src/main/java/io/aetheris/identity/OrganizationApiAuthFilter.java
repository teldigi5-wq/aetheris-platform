package io.aetheris.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Enumeration;
import java.util.Locale;

/**
 * Authenticates Identity's own organization API ({@code /api/orgs/**}): exactly
 * one bearer token that this Identity verifies itself, carrying
 * {@code orgs:read} (GET/HEAD) or {@code orgs:write}. Identity headers from the
 * Gateway are never trusted. The decision uses the decoded servlet path, the
 * same path the controller mapping matches, so encoded variants cannot bypass
 * it (lesson from #449). Failure is a uniform 401.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class OrganizationApiAuthFilter extends OncePerRequestFilter {
    static final String VERIFIED_UID = OrganizationApiAuthFilter.class.getName() + ".uid";
    private static final String ROOT = "/api/orgs";

    private final JwtService jwt;

    public OrganizationApiAuthFilter(JwtService jwt) {
        this.jwt = jwt;
    }

    static boolean isProtected(HttpServletRequest request) {
        String path = (request.getServletPath() == null ? "" : request.getServletPath())
            + (request.getPathInfo() == null ? "" : request.getPathInfo());
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.equals(ROOT) || lower.startsWith(ROOT + "/") || lower.startsWith(ROOT + ";");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!isProtected(request)) {
            chain.doFilter(request, response);
            return;
        }
        Enumeration<String> values = request.getHeaders("Authorization");
        String header = values != null && values.hasMoreElements() ? values.nextElement() : null;
        boolean single = values == null || !values.hasMoreElements();
        String required = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())
            ? "orgs:read" : "orgs:write";
        Long uid = single && header != null && header.startsWith("Bearer ")
            ? jwt.verify(header.substring(7).trim())
                .filter(caller -> caller.scopes().contains(required))
                .map(JwtService.VerifiedCaller::uid).orElse(null)
            : null;
        if (uid == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("Cache-Control", "no-store");
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Unauthorized\"}");
            return;
        }
        request.setAttribute(VERIFIED_UID, uid);
        response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
    }
}
