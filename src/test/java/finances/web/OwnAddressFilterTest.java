package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Which addresses the dashboard answers on, without the web layer. {@code dash.example.com} stands for a public name. */
class OwnAddressFilterTest {

    private final OwnAddressFilter nothingSet = filter("", "", "");

    private static OwnAddressFilter filter(String allowed, String redirectUrl, String clickBase) {
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        return new OwnAddressFilter(messages, allowed, redirectUrl, clickBase);
    }

    private static MockHttpServletResponse send(OwnAddressFilter filter, String path, String host, String site) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (host != null) {
            request.addHeader("Host", host);
        }
        if (site != null) {
            request.addHeader("Sec-Fetch-Site", site);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(chain.getRequest() == null).isEqualTo(response.getStatus() == HttpServletResponse.SC_FORBIDDEN);
        return response;
    }

    private static int status(OwnAddressFilter filter, String host) throws Exception {
        return send(filter, "/", host, null).getStatus();
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "localhost:8080", "LOCALHOST:8080", "app.localhost:8080", "127.0.0.1:8080", "192.168.1.20", "[::1]:8080",
            "[fd00::1]", "box", "my_box:8080", "box.local", "box.lan:8080", "box.home.arpa", "box.internal", "box.example.ts.net", "Box.Example.TS.net.:8443"})
    void anAddressAStrangersNameCannotHaveIsAnswered(String host) throws Exception {
        assertThat(status(nothingSet, host)).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dash.example.com", "dash.example.com:8080", "example.com.", "127.0.0.1.example.com", "localhost.example.com",
            "local.example.com", "box.ts.net.example.com", "evilts.net", "1.2.3.4.5", "999.1.1.example", "", " ", "[::1", "[evil.example.com]:80", "a b.example.com",
            "user@dash.example.com", "0x7f.1"})
    void anyOtherNameIsRefused(String host) throws Exception {
        assertThat(status(nothingSet, host)).isEqualTo(403);
    }

    @Test
    void aBrowserOnASafeConnectionIsAnsweredOnAnyName() throws Exception {
        // Browsers send Sec-Fetch-Site to https and to this machine itself only, and a page cannot set it.
        assertThat(send(nothingSet, "/", "dash.example.com", "none").getStatus()).isEqualTo(200);
        assertThat(send(nothingSet, "/", "dash.example.com", "cross-site").getStatus()).isEqualTo(200);
    }

    @Test
    void aRequestWithoutAHostIsNotFromABrowser() throws Exception {
        assertThat(status(nothingSet, null)).isEqualTo(200);
    }

    @Test
    void theAddressesTheInstallerSetAreAnswered() throws Exception {
        OwnAddressFilter set = filter(" dash.example.com , https://Other.example.com:8443/ ,, ", "https://bank.example.com/settings/bank/callback",
                "https://click.example.com");
        for (String host : new String[] {"dash.example.com", "DASH.example.com:8080", "other.example.com", "bank.example.com", "click.example.com:443"}) {
            assertThat(status(set, host)).as(host).isEqualTo(200);
        }
        assertThat(status(set, "more.dash.example.com")).isEqualTo(403);
        assertThat(status(set, "example.com")).isEqualTo(403);
    }

    @Test
    void aSettingThatIsNoAddressAllowsNothingAndStopsNothing() throws Exception {
        assertThat(status(filter("*, ://, /", "not an address", "::"), "dash.example.com")).isEqualTo(403);
        assertThat(status(filter("*, ://, /", "not an address", "::"), "localhost:8080")).isEqualTo(200);
    }

    @Test
    void theHealthPageAnswersOnAnyNameAndNothingNextToItDoes() throws Exception {
        assertThat(send(nothingSet, "/health", "dash.example.com", null).getStatus()).isEqualTo(200);
        assertThat(send(nothingSet, "/health/", "dash.example.com", null).getStatus()).isEqualTo(403);
        assertThat(send(nothingSet, "/health;/../accounts", "dash.example.com", null).getStatus()).isEqualTo(403);
    }

    @Test
    void theRefusalSaysWhatToDoAndNothingElse() throws Exception {
        MockHttpServletResponse response = send(nothingSet, "/accounts", "dash.example.com", null);
        assertThat(response.getContentAsString()).isEqualTo("address.refused");
        assertThat(response.getContentType()).startsWith("text/plain");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }
}
