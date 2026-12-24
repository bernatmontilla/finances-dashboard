package finances.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * How long a browser may keep the stylesheet and the script. Pages name them with a mark of their content ({@code /app.css?v=…}): that
 * address is kept for a year and not asked for again, so a page does not wait for it, and after an update the mark is another one, so the
 * new file is used at once. Any other address of the same file is asked for every time.
 *
 * <p>Not Spring's own versioned addresses: those look every link of a page up as a file, which made pages with many links slower
 * ({@code docs/decisions/faster-pages.md}).
 */
@Component
class StaticFiles extends OncePerRequestFilter {

    private static final List<String> PATHS = List.of("/app.css", "/app.js");
    private static final String A_YEAR = "max-age=31536000, immutable";

    private final String mark = markOf(PATHS);

    /** Changes when one of the files does. */
    String mark() {
        return mark;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, ("v=" + mark).equals(request.getQueryString()) ? A_YEAR : "no-cache");
        chain.doFilter(request, response);
    }

    private static String markOf(List<String> paths) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String path : paths) {
                try (InputStream in = new ClassPathResource("static" + path).getInputStream()) {
                    digest.update(in.readAllBytes());
                }
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
