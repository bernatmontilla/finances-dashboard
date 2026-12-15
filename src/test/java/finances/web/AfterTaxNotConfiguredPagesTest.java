package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * No after-tax source configured (issue #18): the application starts, the settings page says so with no Test button, and
 * Sync now and the Test address change nothing and fail nothing. Nothing about a business number is on any page.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AfterTaxNotConfiguredPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-aftertax-none");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void withoutASourceTheSectionSaysSoAndNothingFailsOrShowsABusinessNumber() throws Exception {
        String settings = get("/settings/sources").body();
        assertThat(settings).contains("After-tax source").contains("No after-tax source is configured.")
                .doesNotContain("Test the source").doesNotContain("Last value").doesNotContain("Latest fetches");

        HttpResponse<String> syncNow = post("/sync");
        assertThat(syncNow.statusCode()).isEqualTo(302);
        // Issue #19 puts the two headline numbers on the overview: Business available is there as a line that says why there is
        // no number (it used to be absent), and it shows no amount.
        // Issue #724: Business available is the second state of the scope switch on Today.
        String overview = get("/?scope=business").body();
        assertThat(overview).doesNotContain("After-tax").contains("Business available")
                .contains("Not shown: no after-tax source is configured.").doesNotContain("€");

        HttpResponse<String> test = post("/settings/after-tax/test");
        assertThat(test.statusCode()).isEqualTo(302);
        assertThat(test.headers().firstValue("Location").orElseThrow()).endsWith("/settings/sources#after-tax");
        assertThat(get("/settings/sources").statusCode()).isEqualTo(200);
    }

    @Test
    void withoutASourceTheBusinessNumberIsOneLineWithWhyAndWhereToSetItUpNeverAZero() throws Exception {
        String business = get("/?scope=business").body();

        int at = business.indexOf("id=\"headline-title\">Business available<");
        assertThat(at).isGreaterThan(0);
        String headline = business.substring(at, business.indexOf("</section>", at));
        assertThat(headline).contains("Not shown: no after-tax source is configured.").contains("finances.outbound.after-tax.url")
                .contains("href=\"/settings/sources\"").doesNotContain("headline-number").doesNotContain("€");
        String overview = get("/").body();
        assertThat(overview).as("no accounts: no private number either, and no zero").contains("there is no private current account yet")
                .doesNotContain("€0.00");

        HttpResponse<String> buildUp = get("/build-up/business");
        assertThat(buildUp.statusCode()).isEqualTo(200);
        assertThat(buildUp.body()).contains("Not shown: no after-tax source is configured.").doesNotContain("buildup-total")
                .doesNotContain("After-tax available over time").doesNotContain("A chart needs values from two different days.")
                .doesNotContain("<svg");
    }

    @Test
    void withoutASourceTheRunwayPageHasNoBusinessRunway() throws Exception {
        assertThat(get("/runway").body()).doesNotContain("id=\"runway-business\"").doesNotContain("Business runway");
    }
}
