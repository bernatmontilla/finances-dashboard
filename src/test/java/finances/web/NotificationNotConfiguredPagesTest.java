package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.testing.StaleSign;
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

/** No notification channel configured (issue #318): the application starts, the section says so with no test button, and pressing it anyway sends and fails nothing. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationNotConfiguredPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-notifications-none");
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
    void theSectionSaysThereIsNoChannelAndHasNeitherATestButtonNorAForm() throws Exception {
        String page = get("/settings/notifications").body();
        int from = page.indexOf("<section id=\"notifications\">");
        String section = page.substring(from, page.indexOf("</section>", from));

        assertThat(section).contains("No notification channel is configured.").contains("docs/install.md")
                .doesNotContain("Send a test").doesNotContain("action=\"/settings/notifications").doesNotContain("Include amounts and names")
                .doesNotContain(StaleSign.SIGN);
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void pressingTheTestAnywayChangesNothingAndFailsNothing() throws Exception {
        HttpResponse<String> response = post("/settings/notifications/test");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getRawPath()).isEqualTo("/settings/notifications");
        assertThat(get("/settings/notifications").statusCode()).isEqualTo(200);
    }
}
