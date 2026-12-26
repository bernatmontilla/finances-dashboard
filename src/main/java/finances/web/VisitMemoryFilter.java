package finances.web;

import finances.data.VisitMemory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** One visit to a page is one {@link VisitMemory}. A form that is sent has none: it writes, and shows what it wrote. */
@Component
class VisitMemoryFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getMethod().equals("GET");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        VisitMemory.begin();
        try {
            chain.doFilter(request, response);
        } finally {
            VisitMemory.end();
        }
    }
}
