package finances.web;

import finances.money.Regional;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers only on an address that is the dashboard's own. A website can make its own name point to this machine ("DNS rebinding"); the
 * owner's browser then takes the dashboard for a part of that website and lets the website read it. Such a request arrives over plain
 * http with the website's name in {@code Host}, so a request passes only when one of these holds:
 * <ul>
 * <li>it carries {@code Sec-Fetch-Site}: browsers add it on https and to this machine itself only, and a page cannot set it. On https the
 * certificate has already shown that the name is ours;</li>
 * <li>the host is an IP address, or a name no website can own (one word, {@code localhost}, a private-network ending);</li>
 * <li>the host is one the installer set: {@code finances.web.allowed-hosts}, or the host of an address of the dashboard itself that is set
 * for the bank connection or the notifications.</li>
 * </ul>
 * Everything is refused before any page is made, with a plain text that holds no data (the error page has the menu with its counts). See
 * {@code docs/decisions/code-review-2026-12-smaller-risks.md}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class OwnAddressFilter extends OncePerRequestFilter {

    /** A host and an optional port, as in the {@code Host} header. An IPv6 address stands in brackets. */
    private static final Pattern HOST_AND_PORT = Pattern.compile("(\\[[0-9a-f:.]+]|[a-z0-9._-]+)(?::[0-9]{1,5})?");
    private static final Pattern IP_ADDRESS = Pattern.compile("\\[.*]|[0-9]{1,3}(?:\\.[0-9]{1,3}){3}");
    /** Endings that are not handed out on the internet, and the one Tailscale gives to private networks. */
    private static final Set<String> PRIVATE_ENDINGS = Set.of(".localhost", ".local", ".localdomain", ".lan", ".home", ".home.arpa", ".internal",
            ".ts.net");
    /** Says the status and the version only, and {@code deploy/update.sh} and monitors read it. */
    private static final String HEALTH = "/health";

    private final MessageSource messages;
    private final Set<String> ownHosts;

    OwnAddressFilter(MessageSource messages, @Value("${finances.web.allowed-hosts:}") String allowedHosts,
            @Value("${finances.sync.redirect-url:}") String redirectUrl,
            @Value("${finances.outbound.ntfy.click-base-url:}") String clickBaseUrl) {
        this.messages = messages;
        this.ownHosts = Stream.concat(Stream.of(allowedHosts.split(",")), Stream.of(redirectUrl, clickBaseUrl))
                .map(OwnAddressFilter::hostOfSetting).flatMap(Optional::stream).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String host = request.getHeader("Host");
        if (host == null || request.getHeader("Sec-Fetch-Site") != null || HEALTH.equals(request.getRequestURI())
                || hostOf(host).filter(this::isOwn).isPresent()) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("text/plain;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(messages.getMessage("address.refused", null, Regional.locale()));
    }

    private boolean isOwn(String host) {
        return !host.contains(".") || IP_ADDRESS.matcher(host).matches() || ownHosts.contains(host)
                || PRIVATE_ENDINGS.stream().anyMatch(host::endsWith);
    }

    /** The host without its port, in lower case and without the dot that may end a full name; empty when it is not a host. */
    private static Optional<String> hostOf(String header) {
        Matcher matcher = HOST_AND_PORT.matcher(header.strip().toLowerCase(Locale.ROOT));
        return matcher.matches() ? Optional.of(matcher.group(1).replaceFirst("\\.$", "")).filter(host -> !host.isEmpty()) : Optional.empty();
    }

    /** The host of a setting: a host, or a whole address of which only the host counts. */
    private static Optional<String> hostOfSetting(String setting) {
        return hostOf(setting.strip().replaceFirst("^[A-Za-z]+://", "").replaceFirst("[/?#].*$", ""));
    }
}
