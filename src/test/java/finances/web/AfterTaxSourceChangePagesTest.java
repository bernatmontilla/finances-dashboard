package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.sync.FakeAfterTaxSource;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * The notice and the two answers when the after-tax source changed (issue #45), through the real application on a temporary data folder. The values of
 * an earlier source are rows with a fingerprint other than the current one. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AfterTaxSourceChangePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String EARLIER = "e".repeat(64);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-aftertax-change");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeAfterTaxSource startSource() {
        try {
            return new FakeAfterTaxSource();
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
    AccountService accounts;

    @BeforeEach
    void empty() {
        for (String table : new String[] {"after_tax_reserved", "after_tax_value", "after_tax_fetch", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        long business = accounts.addManual("Example Bank business", Scope.BUSINESS, Kind.CURRENT, "").id();
        accounts.addBalance(business, Money.eur(15_000), LocalDate.now());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery()) + (target.getRawFragment() == null ? "" : "#" + target.getRawFragment());
    }

    /** A value of an earlier source: the fingerprint is not the current one. Returns its id. */
    private long earlier(String asOf, long cents) {
        jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, gross_balance_cents, mismatch, source_fingerprint) values (?, ?, ?, 2000000, 0, ?)")
                .params(asOf, asOf, cents, EARLIER).update();
        long id = jdbc.sql("select max(id) from after_tax_value").query(Long.class).single();
        jdbc.sql("insert into after_tax_reserved (value_id, position, label, amount_cents) values (?, 0, 'VAT', 420000)").param(id).update();
        return id;
    }

    private void threeEarlier() {
        earlier("2026-01-02T12:00:00Z", 100_000);
        earlier("2026-01-03T12:00:00Z", 110_000);
        earlier("2026-01-04T12:00:00Z", 123_456);
    }

    /** The source answers with the newest of the earlier values, so the fetch an answer starts adds no second copy of it (hard rule 10). */
    private static void sourceAnswersWithTheNewestEarlierValue() {
        SOURCE.answer(FakeAfterTaxSource.available(java.time.Instant.parse("2026-01-04T12:00:00Z"), 123_456));
    }

    /** Waits until the fetch the owner's answer started has written its record (a fetch records itself when it ends). */
    private void awaitFetchRecords(long expected) throws InterruptedException {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (count("after_tax_fetch") < expected && System.nanoTime() < end) {
            Thread.sleep(50);
        }
        assertThat(count("after_tax_fetch")).isEqualTo(expected);
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private static void assertNothingSecretIn(String page) {
        assertThat(page).doesNotContain("127.0.0.1").doesNotContain(FakeAfterTaxSource.PATH).doesNotContain(SOURCE.url()).doesNotContain(EARLIER);
    }

    // ----- the notice

    @Test
    void settingsAndTheBuildUpPageShowTheCountAndTheDatesAndNoValueAndNeverTheAddress() throws Exception {
        threeEarlier();

        String settings = get("/settings/sources").body();
        String buildUp = get("/build-up/business").body();

        for (String page : new String[] {settings, buildUp}) {
            assertThat(page).contains("The after-tax source changed; 3 older values from the previous source, from 2 January 2026 to 4 January 2026, are set apart.")
                    .contains("Same source, keep the history").doesNotContain("1,234.56").doesNotContain("12,345");
            assertNothingSecretIn(page);
        }
        assertThat(settings).contains("No value received yet.").contains("Remove the old history").contains("/settings/after-tax/old-history/remove");
        assertThat(buildUp).contains("Not shown: the after-tax source has not given a valid value yet.").contains("Remove the old history in Settings")
                .doesNotContain("/settings/after-tax/old-history/remove").doesNotContain(StaleSign.SIGN);
    }

    @Test
    void oneValueShowsASingleDate() throws Exception {
        earlier("2026-01-02T12:00:00Z", 100_000);

        String settings = get("/settings/sources").body();

        assertThat(settings).contains("The after-tax source changed; 1 older value from the previous source, dated 2 January 2026, is set apart.");
    }

    @Test
    void severalValuesOnOneDayShowASingleDateToo() throws Exception {
        earlier("2026-01-02T10:00:00Z", 100_000);
        earlier("2026-01-02T14:00:00Z", 110_000);

        assertThat(get("/settings/sources").body()).contains("2 older values from the previous source, dated 2 January 2026, are set apart.");
    }

    @Test
    void withNothingSetApartThereIsNoNoticeAndNoButton() throws Exception {
        assertThat(get("/settings/sources").body()).doesNotContain("are set apart").doesNotContain("Same source, keep the history");
        assertThat(get("/build-up/business").body()).doesNotContain("are set apart").doesNotContain("Same source, keep the history");
    }

    // ----- the fetch list (issue #625)

    @Test
    void theFetchListSaysWhichFetchesWereMadeFromThePreviousSourceAndNeverShowsTheAddress() throws Exception {
        jdbc.sql("insert into after_tax_fetch (started_at, finished_at, trigger, outcome, source_fingerprint) values ('2026-01-02T04:30:00Z', '2026-01-02T04:30:01Z', 'scheduled', 'ok', ?)")
                .param(EARLIER).update();
        jdbc.sql("insert into after_tax_fetch (started_at, finished_at, trigger, outcome) values ('2026-01-03T04:30:00Z', '2026-01-03T04:30:01Z', 'scheduled', 'ok')").update();

        String settings = get("/settings/sources").body();

        assertThat(settings).contains("from the previous source");
        assertThat(settings.split("from the previous source", -1).length - 1).as("only the fetch of the earlier address is marked").isEqualTo(1);
        assertNothingSecretIn(settings);
    }

    // ----- same source

    @Test
    void sameSourceBringsTheOldValuesBackAndASecondPostChangesNothing() throws Exception {
        threeEarlier();
        sourceAnswersWithTheNewestEarlierValue();
        int requests = SOURCE.requests().size();

        HttpResponse<String> kept = post("/settings/after-tax/old-history/keep", "");

        assertThat(kept.statusCode()).isEqualTo(302);
        assertThat(location(kept)).isEqualTo("/settings/sources?afterTax=kept#after-tax");
        String settings = get("/settings/sources?afterTax=kept").body();
        assertThat(settings).contains("The older values are part of this source again.").doesNotContain("are set apart");
        String buildUp = get("/build-up/business").body();
        assertThat(buildUp).doesNotContain("are set apart").contains("€1,234.56");
        awaitFetchRecords(1); // the first answer started one fetch (issue #685); a second answer meanwhile could meet its write lock
        long values = count("after_tax_value");

        assertThat(post("/settings/after-tax/old-history/keep", "").statusCode()).isEqualTo(302);

        assertThat(count("after_tax_value")).isEqualTo(values);
        assertThat(get("/settings/sources").body()).doesNotContain("are set apart");
        awaitFetchRecords(1); // the second, with nothing set apart, started none
        assertThat(SOURCE.requests()).hasSize(requests + 1);
        assertThat(jdbc.sql("select trigger from after_tax_fetch").query(String.class).single()).isEqualTo("user");
    }

    @Test
    void sameSourceStartsOneFetchWhoseFailureIsRecordedLikeAnyOther() throws Exception {
        threeEarlier();
        SOURCE.answer(500, "");

        post("/settings/after-tax/old-history/keep", "");

        awaitFetchRecords(1);
        assertThat(jdbc.sql("select outcome from after_tax_fetch").query(String.class).single()).isNotEqualTo("ok");
        assertThat(count("after_tax_value")).as("a failed fetch leaves what is stored").isEqualTo(3);
    }

    @Test
    void fromTheBuildUpPageItGoesBackThereAndAnUnknownFromGoesToSettings() throws Exception {
        earlier("2026-01-02T12:00:00Z", 100_000);
        SOURCE.answer(FakeAfterTaxSource.available(java.time.Instant.parse("2026-01-02T12:00:00Z"), 100_000));

        assertThat(location(post("/settings/after-tax/old-history/keep", "from=build-up"))).isEqualTo("/build-up/business");
        awaitFetchRecords(1); // the first answer's fetch writes; a second answer meanwhile could meet its write lock
        assertThat(location(post("/settings/after-tax/old-history/keep", "from=https%3A%2F%2Fevil.example.com"))).isEqualTo("/settings/sources?afterTax=kept#after-tax");
    }

    // ----- remove

    @Test
    void theConfirmPageShowsTheCountAndTheDatesAndDeletesNothingUntilThePost() throws Exception {
        threeEarlier();

        HttpResponse<String> confirm = get("/settings/after-tax/old-history/remove");

        assertThat(confirm.statusCode()).isEqualTo(200);
        assertThat(confirm.body()).contains("Remove the old after-tax history").contains("3 older values from the previous source, from 2 January 2026 to 4 January 2026")
                .contains("action=\"/settings/after-tax/old-history/remove\"");
        assertNothingSecretIn(confirm.body());
        assertThat(count("after_tax_value")).isEqualTo(3);
        assertThat(count("after_tax_reserved")).isEqualTo(3);
    }

    @Test
    void theConfirmPageWithNothingSetApartSaysSo() throws Exception {
        assertThat(get("/settings/after-tax/old-history/remove").body()).contains("Nothing is set apart, so there is nothing to remove.");
    }

    @Test
    void theRemovePostDeletesOnlyTheSetApartValuesAndTheirLinesAndLeavesTheCurrentSourceButStartsOneFetch() throws Exception {
        threeEarlier();
        SOURCE.answer(FakeAfterTaxSource.available(java.time.Instant.parse("2026-01-05T12:00:00Z"), 99_000));
        assertThat(post("/settings/after-tax/test", "").statusCode()).isEqualTo(302);
        assertThat(count("after_tax_value")).isEqualTo(4);
        long fetches = count("after_tax_fetch");

        HttpResponse<String> removed = post("/settings/after-tax/old-history/remove", "");

        assertThat(location(removed)).isEqualTo("/settings/sources?afterTax=removed#after-tax");
        awaitFetchRecords(fetches + 1); // the answer started one fetch (issue #685); it adds no second copy of the current value
        assertThat(count("after_tax_value")).isEqualTo(1);
        assertThat(count("after_tax_reserved")).isZero();
        assertThat(get("/settings/sources?afterTax=removed").body()).contains("The old history was removed.").doesNotContain("are set apart");
    }

    @Test
    void aRemovePostWithNothingSetApartDeletesNothingAndSaysSo() throws Exception {
        SOURCE.answer(FakeAfterTaxSource.available(java.time.Instant.parse("2026-01-05T12:00:00Z"), 99_000));
        assertThat(post("/settings/after-tax/test", "").statusCode()).isEqualTo(302);

        HttpResponse<String> removed = post("/settings/after-tax/old-history/remove", "");

        assertThat(location(removed)).isEqualTo("/settings/sources?afterTax=none#after-tax");
        assertThat(count("after_tax_value")).isEqualTo(1);
        assertThat(get("/settings/sources?afterTax=none").body()).contains("Nothing was set apart any more, so nothing was removed.");
    }
}
