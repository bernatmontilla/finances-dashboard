package finances.outbound;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Every message to the notification channel goes through here and nowhere else (AGENTS.md hard rule 7), to the one topic URL the installer
 * configured ({@code finances.outbound.ntfy.url}, docs/decisions/arch-notifications-ntfy.md): {@code POST <url>} with the text as the UTF-8 body,
 * the title as an RFC 2047 encoded header (so a label with any character works), {@code Priority}, a {@code Click} link when
 * {@code finances.outbound.ntfy.click-base-url} is set, and the token as a bearer token when there is one. A redirect is never followed. The
 * whole exchange, up to the last byte of the answer, has ten seconds; any 2xx answer is success and its body is discarded. Nothing here logs,
 * and no exception holds the URL, the token, the title or the text (hard rule 11). Modelled on {@link PrivateExpensesClient}.
 */
@Component
public class NtfyClient {

    public static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final NtfyToken token;
    private final URI url;
    private final String clickBase;
    private final Duration timeout;
    private final HttpClient http;

    @Autowired
    public NtfyClient(NtfyToken token, @Value("${finances.outbound.ntfy.url:}") String url,
            @Value("${finances.outbound.ntfy.click-base-url:}") String clickBase) {
        this(token, url, clickBase, TIMEOUT);
    }

    /** With a shorter timeout, for tests. */
    public NtfyClient(NtfyToken token, String url, String clickBase, Duration timeout) {
        this.token = token;
        this.url = checked(url, "finances.outbound.ntfy.url");
        URI base = checked(clickBase == null ? null : stripTrailingSlashes(clickBase.strip()), "finances.outbound.ntfy.click-base-url");
        this.clickBase = base == null ? null : base.toString();
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static String stripTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    /**
     * Empty means "not set"; else an absolute http or https address of a host, without credentials, query or fragment. The message names the
     * property and never quotes the value.
     */
    private static URI checked(String value, String property) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(value.strip());
            boolean schemeOk = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
            if (!schemeOk || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (RuntimeException e) {
            throw new IllegalStateException(
                    property + " must be an http or https address of a host, without credentials, query or fragment.");
        }
    }

    /** The most the whole exchange may take. */
    public Duration timeout() {
        return timeout;
    }

    /** Whether a channel is configured. */
    public boolean configured() {
        return url != null;
    }

    /** Whether the configured address is https (false when none is configured). */
    public boolean https() {
        return url != null && "https".equals(url.getScheme());
    }

    /** The host of the configured address, or null when none is configured. It is for deciding, never for showing. */
    public String host() {
        return url == null ? null : url.getHost();
    }

    /** Whether the token file exists. */
    public boolean tokenPresent() {
        return token.present();
    }

    /**
     * Posts one message. {@code pagePath} is the page the message leads to, starting with a slash; it is sent as a {@code Click} link only
     * when a click base address is configured. Any answer but 2xx, and any failure, is a {@link NtfyException} with a short code.
     */
    public void send(String title, String text, int priority, String pagePath) {
        if (url == null) {
            throw new NtfyException(NtfyException.Reason.NOT_CONFIGURED);
        }
        if (priority < 1 || priority > 5) {
            throw new IllegalArgumentException("priority");
        }
        Optional<String> bearer = token.read();
        HttpRequest.Builder builder = HttpRequest.newBuilder(url)
                .POST(HttpRequest.BodyPublishers.ofString(text, StandardCharsets.UTF_8))
                .timeout(timeout)
                .header("Content-Type", "text/plain; charset=utf-8")
                .header("Title", encodedWord(title))
                .header("Priority", Integer.toString(priority));
        if (clickBase != null) {
            builder.header("Click", clickBase + pagePath);
        }
        bearer.ifPresent(value -> builder.header("Authorization", "Bearer " + value));
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<HttpResponse<Void>> pending = http.sendAsync(builder.build(), HttpResponse.BodyHandlers.discarding());
        HttpResponse<Void> response = await(pending, deadline);
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            throw new NtfyException(NtfyException.Reason.STATUS, response.statusCode());
        }
    }

    /** RFC 2047 "encoded word": any text, including non-ASCII, travels as ASCII in a header. */
    static String encodedWord(String text) {
        return "=?UTF-8?B?" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    /** Waits for the end of the exchange (the answer's body is discarded by the handler) until the deadline. */
    private HttpResponse<Void> await(CompletableFuture<HttpResponse<Void>> pending, long deadline) {
        try {
            return pending.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new NtfyException(NtfyException.Reason.TIMEOUT);
        } catch (ExecutionException e) {
            throw new NtfyException(e.getCause() instanceof HttpTimeoutException
                    ? NtfyException.Reason.TIMEOUT : NtfyException.Reason.UNREACHABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pending.cancel(true);
            throw new NtfyException(NtfyException.Reason.UNREACHABLE);
        }
    }
}
