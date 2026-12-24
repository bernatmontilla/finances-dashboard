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
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * How long a browser may keep the stylesheet, which it needs before it can draw a page. Pages name it with a mark of its content
 * ({@code /app.css?v=…}): that address is kept for a year and not asked for again, and after an update the mark is another one, so the new
 * stylesheet is used at once. Any other address of it is asked for every time.
 *
 * <p>Not Spring's own versioned addresses: those look every link of a page up as a file, which made pages with many links slower
 * ({@code docs/decisions/faster-pages.md}).
 */
@Component
class StylesheetCaching extends OncePerRequestFilter {

    private static final String PATH = "/app.css";
    private static final String A_YEAR = "max-age=31536000, immutable";

    private final String mark = markOf(PATH);

    /** Changes when the stylesheet does. */
    String mark() {
        return mark;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATH.equals(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, ("v=" + mark).equals(request.getQueryString()) ? A_YEAR : "no-cache");
        chain.doFilter(request, response);
    }

    private static String markOf(String path) {
        try (InputStream in = new ClassPathResource("static" + path).getInputStream()) {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()), 0, 8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
