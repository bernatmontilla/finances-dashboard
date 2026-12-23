package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.sync.FakeNtfy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The overview's item for a failing notification channel (issue #414), through the real application on a temporary data folder and a fake ntfy
 * on this machine: it shows when the newest attempt failed, goes when a send works, is absent with no attempt or no channel, and never carries the
 * address or the token. The steps build on each other, so they run in order. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OverviewNotificationPagesTest {

    private static final String TOKEN = "fictional-token-0123456789";
    private static final Path DATA = createTempDataFolder();
    private static final FakeNtfy NTFY = startNtfy();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.ntfy.url", NTFY::url);
        registry.add("finances.outbound.ntfy.click-base-url", () -> NTFY.base() + "/");
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            Path folder = Files.createTempDirectory("finances-test-notifications");
            Files.createDirectories(folder.resolve("secrets"));
            Files.writeString(folder.resolve("secrets").resolve("ntfy-token"), TOKEN + "\n");
            return folder;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeNtfy startNtfy() {
        try {
            return new FakeNtfy();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        NTFY.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    /** Without any account the setup list takes the place of the Needs you card. */
    @BeforeEach
    void anAccountIsInUse() {
        if (accounts.list(false).isEmpty()) {
            accounts.addManual("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "");
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The html of the Needs you card. */
    private String needsYou() throws Exception {
        String page = get("/").body();
        int from = page.indexOf("id=\"needs-you\"");
        assertThat(from).as("the card is on the page").isPositive();
        assertThat(page).doesNotContain(TOKEN).doesNotContain(NTFY.url()).doesNotContain(FakeNtfy.PATH);
        return page.substring(from, page.indexOf("</section>", from));
    }

    private void pressTest() throws Exception {
        assertThat(post("/settings/notifications/test", "").statusCode()).isEqualTo(302);
    }

    @Test
    @Order(1)
    void aChannelWithNoAttemptYetShowsNoItemAndLoadingTheOverviewSendsNothing() throws Exception {
        String needs = needsYou();

        assertThat(needs).doesNotContain("notification-channel").contains("Nothing needs you");
        assertThat(NTFY.requests()).as("a page never sends anything").isEmpty();
    }

    @Test
    @Order(2)
    void aRefusedTestShowsTheItemWithTheReasonTheTimeAndTheLinkAndNoStatusOrAddress() throws Exception {
        NTFY.answer(500);
        pressTest();

        String needs = needsYou();

        assertThat(needs).containsOnlyOnce("id=\"notification-channel\"").contains("need-card warn")
                .contains("The last notification could not be sent (the server refused the message, ")
                .contains("Nothing reaches your phone until a send works again.").contains("href=\"/settings/notifications\"")
                .contains("Send a test in Settings").contains("<span class=\"need-sign\" aria-hidden=\"true\">!</span>")
                .doesNotContain("Nothing needs you").doesNotContain("status 500");
        assertThat(NTFY.requests()).as("only the one test; the overview added none").hasSize(1);
    }

    @Test
    @Order(3)
    void theItemGoesWhenASendWorksAndNothingNeedsYouAgain() throws Exception {
        NTFY.answer(200);
        pressTest();

        String needs = needsYou();

        assertThat(needs).doesNotContain("notification-channel").contains("Nothing needs you");
    }

    @Test
    @Order(4)
    void anUnknownReasonCodeShowsTheUnexpectedText() throws Exception {
        jdbc.sql("insert into notification_attempts (at, kind, outcome, reason, status) values (:at, 'test', 'failed', 'something-new', null)")
                .param("at", Instant.now().toString()).update();

        assertThat(needsYou()).contains("The last notification could not be sent (something unexpected went wrong, ")
                .doesNotContain("something-new");
    }
}
