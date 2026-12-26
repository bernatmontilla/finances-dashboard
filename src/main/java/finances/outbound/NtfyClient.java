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
 * Every message to the notification channel goes through here and nowhere else (AGENTS.md hard rule 7), to the one topic URL the owner set in
 * Settings ({@link NtfyAddress}) or else the installer configured ({@code finances.outbound.ntfy.url},
 * docs/decisions/arch-notifications-ntfy.md): {@code POST <url>} with the text as the UTF-8 body,
 * the title as an RFC 2047 encoded header (so a label with any character works), {@code Priority}, a {@code Click} link when
 * the dashboard's own address is set, and the token as a bearer token when there is one. A redirect is never followed. The
 * whole exchange, up to the last byte of the answer, has ten seconds; any 2xx answer is success and its body is discarded. Nothing here logs,
 * and no exception holds the URL, the token, the title or the text (hard rule 11). Modelled on {@link PrivateExpensesClient}.
 */
@Component
public class NtfyClient {

    public static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final NtfyToken token;
    private final NtfyAddress address; // null in tests that only use the configured address
    private final URI configuredUrl;
    private final String configuredClickBase;
    private final Duration timeout;
    private final HttpClient http;

    @Autowired
    public NtfyClient(NtfyToken token, NtfyAddress address, @Value("${finances.outbound.ntfy.url:}") String url,
            @Value("${finances.outbound.ntfy.click-base-url:}") String clickBase) {
        this(token, address, url, clickBase, TIMEOUT);
    }

    /** With a shorter timeout, for tests. */
    public NtfyClient(NtfyToken token, String url, String clickBase, Duration timeout) {
        this(token, null, url, clickBase, timeout);
    }

    /** The same, with the address the owner may set in Settings. */
    public NtfyClient(NtfyToken token, NtfyAddress address, String url, String clickBase, Duration timeout) {
        this.token = token;
        this.address = address;
        this.configuredUrl = checked(url, "finances.outbound.ntfy.url");
        this.configuredClickBase = checkedBase(clickBase, "finances.outbound.ntfy.click-base-url");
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
    static URI checked(String value, String property) {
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

    /** The same for an address that paths are put behind: no slash at the end. */
    static String checkedBase(String value, String property) {
        URI base = checked(value == null ? null : stripTrailingSlashes(value.strip()), property);
        return base == null ? null : base.toString();
    }

    /** Where messages go now: the address the owner set in Settings, else the one the installer configured, else null. */
    private NtfyAddress.Channel channel() {
        return ownChannel().orElse(configuredUrl == null ? null : new NtfyAddress.Channel(configuredUrl, configuredClickBase));
    }

    /** The address the owner set in Settings, if any. It holds the topic name: only for the page it was set on. */
    public Optional<NtfyAddress.Channel> ownChannel() {
        return address == null ? Optional.empty() : address.channel();
    }

    /** Where the owner's address is kept: Settings makes, changes and removes it there. */
    public NtfyAddress address() {
        return address;
    }

    /**
     * Whether the token goes along: it was put there for the server the installer configured, so it never travels to another host the owner
     * chose later. Without a configured address it belongs to the one the owner set, except on the public server: an address there needs none, and the
     * token may be left from a server of before.
     */
    private boolean tokenBelongsTo(NtfyAddress.Channel channel) {
        if (channel == null) {
            return true;
        }
        if (configuredUrl == null) {
            return !address.onPublicServer(channel);
        }
        return configuredUrl.getScheme().equals(channel.url().getScheme())
                && configuredUrl.getHost().equalsIgnoreCase(channel.url().getHost()) && configuredUrl.getPort() == channel.url().getPort();
    }

    /** Whether the installer configured an address. */
    public boolean installed() {
        return configuredUrl != null;
    }

    /** The address of the dashboard the installer configured for links in messages, or null. */
    public String configuredLink() {
        return configuredClickBase;
    }

    /** The most the whole exchange may take. */
    public Duration timeout() {
        return timeout;
    }

    /** Whether a channel is configured. */
    public boolean configured() {
        return channel() != null;
    }

    /** Whether the configured address is https (false when none is configured). */
    public boolean https() {
        NtfyAddress.Channel channel = channel();
        return channel != null && "https".equals(channel.url().getScheme());
    }

    /** The host of the configured address, or null when none is configured. It is for deciding, never for showing. */
    public String host() {
        NtfyAddress.Channel channel = channel();
        return channel == null ? null : channel.url().getHost();
    }

    /** Whether there is a token file that goes along with a message. */
    public boolean tokenPresent() {
        return token.present() && tokenBelongsTo(channel());
    }

    /**
     * Posts one message. {@code pagePath} is the page the message leads to, starting with a slash; it is sent as a {@code Click} link only
     * when a click base address is configured. Any answer but 2xx, and any failure, is a {@link NtfyException} with a short code.
     */
    public void send(String title, String text, int priority, String pagePath) {
        NtfyAddress.Channel channel = channel();
        if (channel == null) {
            throw new NtfyException(NtfyException.Reason.NOT_CONFIGURED);
        }
        if (priority < 1 || priority > 5) {
            throw new IllegalArgumentException("priority");
        }
        Optional<String> bearer = tokenBelongsTo(channel) ? token.read() : Optional.empty();
        HttpRequest.Builder builder = HttpRequest.newBuilder(channel.url())
                .POST(HttpRequest.BodyPublishers.ofString(text, StandardCharsets.UTF_8))
                .timeout(timeout)
                .header("Content-Type", "text/plain; charset=utf-8")
                .header("Title", encodedWord(title))
                .header("Priority", Integer.toString(priority));
        if (channel.clickBase() != null) {
            builder.header("Click", channel.clickBase() + pagePath);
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
