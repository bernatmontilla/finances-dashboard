package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakePrivateExpensesSource;
import finances.sync.PrivateExpensesService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The notice and the two answers when the private-expenses source changed (issue #681), through the real application on a temporary data folder.
 * The stored answer of an earlier source is a state row (and fetch rows) with a fingerprint other than the current one. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrivateExpensesSourceChangePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakePrivateExpensesSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String EARLIER = "e".repeat(64);
    private static final String DAY = LocalDate.now().minusDays(10).toString();
    private static final Instant AS_OF = Instant.parse("2026-11-26T12:00:00Z");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.private-expenses.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-private-expenses-change");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakePrivateExpensesSource startSource() {
        try {
            return new FakePrivateExpensesSource();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        SOURCE.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PrivateExpensesService service;

    @BeforeEach
    void empty() {
        jdbc.sql("delete from private_expenses_state").update();
        jdbc.sql("delete from private_expenses_fetch").update();
        jdbc.sql("delete from transactions where account_id in (select id from account where source = 'bookkeeping')").update();
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery()) + (target.getRawFragment() == null ? "" : "#" + target.getRawFragment());
    }

    /** Two stored expenses of an earlier source: fetched, then the stamp of the state row and the fetch rows is made another one. */
    private void earlierSource() {
        SOURCE.answerExpenses(AS_OF, FakePrivateExpensesSource.expense("exp-1", DAY, 1234, "Corner Grocery", "Things"),
                FakePrivateExpensesSource.expense("exp-2", DAY, 2000, "Example Gym", "Things"));
        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);
        jdbc.sql("update private_expenses_state set source_fingerprint = ?").param(EARLIER).update();
        jdbc.sql("update private_expenses_fetch set source_fingerprint = ?").param(EARLIER).update();
    }

    private long counted() {
        return jdbc.sql("select count(*) from transactions where reference like 'exp-%' and no_longer_reported_at is null").query(Long.class).single();
    }

    private static void assertNothingSecretIn(String page) {
        assertThat(page).doesNotContain("127.0.0.1").doesNotContain(FakePrivateExpensesSource.PATH).doesNotContain(SOURCE.url()).doesNotContain(EARLIER);
    }

    // ----- the notice

    @Test
    void thePagesSayFetchingWaitsAndNeverShowTheAddress() throws Exception {
        earlierSource();

        String settings = get("/settings").body();
        String overview = get("/").body();
        String transactions = get("/transactions").body();

        assertThat(settings).contains("The private-expenses source changed; 2 expenses from the previous source, dated 2026-11-26, are still counted.")
                .contains("Same source, go on fetching").contains("/settings/private-expenses/old-source/same")
                .contains("/settings/private-expenses/old-source/another").contains("the source&#39;s address changed");
        assertThat(overview).contains("The private-expenses source changed: fetching waits for your answer.");
        assertThat(transactions).contains("Answer in Settings");
        for (String page : new String[] {settings, overview, transactions}) {
            assertNothingSecretIn(page);
        }
        assertThat(counted()).isEqualTo(2L);
    }

    @Test
    void withNothingHeldThereIsNoNoticeAndNoButton() throws Exception {
        assertThat(get("/settings").body()).doesNotContain("Same source, go on fetching").doesNotContain("old-source/another");
        assertThat(get("/").body()).doesNotContain("fetching waits for your answer");
    }

    @Test
    void theTestButtonSaysNothingWasFetchedAndMakesNoRequest() throws Exception {
        earlierSource();
        int requests = SOURCE.requests().size();

        HttpResponse<String> pressed = post("/settings/private-expenses/test");

        assertThat(location(pressed)).isEqualTo("/settings?privateExpenses=sourcechanged#private-expenses");
        assertThat(get(location(pressed)).body()).contains("so nothing was fetched");
        assertThat(SOURCE.requests()).hasSize(requests);
    }

    // ----- the fetch list

    @Test
    void theFetchListMarksOnlyTheFetchesOfThePreviousSource() throws Exception {
        earlierSource();
        jdbc.sql("insert into private_expenses_fetch (started_at, finished_at, trigger, outcome, requested_from, as_of, source_fingerprint) values "
                + "('2026-11-27T12:00:00Z', '2026-11-27T12:00:01Z', 'scheduled', 'ok', '2026-08-28', '2026-11-27T12:00:00Z', null)").update();

        String settings = get("/settings").body();

        assertThat(settings.split("from the previous source", -1).length - 1)
                .as("the notice says it once and the one stamped fetch is marked once").isEqualTo(2);
    }

    // ----- same source

    @Test
    void sameSourceLetsFetchingGoOnAndASecondPostChangesNothing() throws Exception {
        earlierSource();

        HttpResponse<String> kept = post("/settings/private-expenses/old-source/same");

        assertThat(kept.statusCode()).isEqualTo(302);
        assertThat(location(kept)).isEqualTo("/settings?privateExpenses=kept#private-expenses");
        String settings = get("/settings?privateExpenses=kept").body();
        assertThat(settings).contains("Fetching goes on with this source.").doesNotContain("are still counted").doesNotContain("from the previous source");
        assertThat(get("/").body()).doesNotContain("fetching waits for your answer");

        HttpResponse<String> again = post("/settings/private-expenses/old-source/same");
        assertThat(location(again)).isEqualTo("/settings?privateExpenses=none#private-expenses");
        assertThat(get(location(again)).body()).contains("Nothing was waiting for an answer");
        assertThat(counted()).isEqualTo(2L);
    }

    // ----- another source

    @Test
    void theConfirmPageChangesNothingAndThePostMarksTheExpensesNoLongerReportedAndDeletesNothing() throws Exception {
        earlierSource();

        String confirm = get("/settings/private-expenses/old-source/another").body();

        assertThat(confirm).contains("2 expenses from the previous source").contains("Another source, stop counting them").contains("Keep waiting");
        assertNothingSecretIn(confirm);
        assertThat(counted()).as("a GET changes nothing").isEqualTo(2L);

        HttpResponse<String> answered = post("/settings/private-expenses/old-source/another");

        assertThat(location(answered)).isEqualTo("/settings?privateExpenses=another#private-expenses");
        assertThat(get(location(answered)).body()).contains("The stored expenses are no longer counted.").doesNotContain("are still counted");
        assertThat(counted()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions where reference like 'exp-%'").query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("select count(*) from private_expenses_state").query(Long.class).single()).isZero();
        assertThat(get("/").body()).doesNotContain("fetching waits for your answer");
    }

    @Test
    void anAnswerOfAnotherSourceWithNothingHeldChangesNothingAndSaysSo() throws Exception {
        assertThat(get("/settings/private-expenses/old-source/another").body()).contains("Nothing is waiting for an answer").doesNotContain("stop counting them");

        HttpResponse<String> answered = post("/settings/private-expenses/old-source/another");

        assertThat(location(answered)).isEqualTo("/settings?privateExpenses=none#private-expenses");
        assertThat(get(location(answered)).body()).contains("Nothing was waiting for an answer");
    }

    @Test
    void anUnknownNoticeCodeInTheAddressIsIgnored() throws Exception {
        assertThat(get("/settings?privateExpenses=%3Cscript%3E").body()).doesNotContain("<script>");
    }
}
