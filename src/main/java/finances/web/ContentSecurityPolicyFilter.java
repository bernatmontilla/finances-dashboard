package finances.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * What a page may load and do (issues #306, #371): scripts only from the app itself (the one local script file, never an inline script and never one from
 * another host), and nothing at all from another host: styles, images, fonts and connections only from the app (the stylesheet is {@code /app.css}; no
 * {@code style} attribute, no {@code <style>} element and no {@code data:} image is used), no plug-in content, no {@code <base>} and no framing.
 * The header is set before anything else can answer, so a page, a static file, an error page and the refusal of
 * {@link SameOriginFilter} all carry it. See {@code docs/decisions/306-local-script.md} and {@code docs/decisions/371-more-csp-directives.md}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class ContentSecurityPolicyFilter extends OncePerRequestFilter {

    static final String POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Content-Security-Policy", POLICY);
        chain.doFilter(request, response);
    }
}
