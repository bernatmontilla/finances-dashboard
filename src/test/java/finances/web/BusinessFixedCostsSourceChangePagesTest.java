package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakeBusinessFixedCostsSource;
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
 * The notice and the answer when the business-fixed-costs source changed (issue #626), through the real application on a temporary data folder.
 * The list of an earlier source is a state row (and fetch rows) with a fingerprint other than the current one. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BusinessFixedCostsSourceChangePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeBusinessFixedCostsSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String EARLIER = "e".repeat(64);
    private static final LocalDate TODAY = LocalDate.now();
    /** Later this month (or today): still to come on the overview. */
    private static final String THIS_MONTH = TODAY.withDayOfMonth(TODAY.lengthOfMonth()).toString();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.business-fixed-costs.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-business-fixed-costs-change");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeBusinessFixedCostsSource startSource() {
        try {
            return new FakeBusinessFixedCostsSource();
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

    @BeforeEach
    void empty() {
        for (String table : new String[] {"business_fixed_cost", "business_fixed_costs_state", "business_fixed_costs_fetch"}) {
            jdbc.sql("delete from " + table).update();
        }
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

    /** A stored list of an earlier source: two costs, stamped with a fingerprint that is not the current one. */
    private void earlierList() {
        jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of, source_fingerprint) values (1, '2026-11-26T12:00:00Z', ?)").param(EARLIER).update();
        jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due, counterparty) values "
                + "('fc-1', 'Office rent', 100000, 'EUR', 'monthly', ?, 'Example Landlord'), ('fc-2', 'Liability insurance', 123456, 'EUR', 'yearly', ?, null)")
                .params(THIS_MONTH, THIS_MONTH).update();
        jdbc.sql("insert into business_fixed_costs_fetch (started_at, finished_at, trigger, outcome, as_of, stored, source_fingerprint) values "
                + "('2026-11-26T12:00:00Z', '2026-11-26T12:00:01Z', 'scheduled', 'ok', '2026-11-26T12:00:00Z', 2, ?)").param(EARLIER).update();
    }

    /** Waits until the fetch the owner's answer started has written its record (a fetch records itself when it ends). */
    private void awaitFetchRecords(long expected) throws InterruptedException {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (fetchRecords() < expected && System.nanoTime() < end) {
            Thread.sleep(50);
        }
        assertThat(fetchRecords()).isEqualTo(expected);
    }

    private long fetchRecords() {
        return jdbc.sql("select count(*) from business_fixed_costs_fetch").query(Long.class).single();
    }

    private static void assertNothingSecretIn(String page) {
        assertThat(page).doesNotContain("127.0.0.1").doesNotContain(FakeBusinessFixedCostsSource.PATH).doesNotContain(SOURCE.url()).doesNotContain(EARLIER);
    }

    // ----- the notice

    @Test
    void thePagesSayTheListWasSetApartAndShowNoneOfItAndNeverTheAddress() throws Exception {
        earlierList();

        String settings = get("/settings/sources").body();
        String fixedCosts = get("/fixed-costs").body();
        String overview = get("/").body();

        for (String page : new String[] {settings, fixedCosts}) {
            assertThat(page).contains("The business-fixed-costs source changed; 2 fixed costs from the previous source, dated 26 November 2026, are set apart.")
                    .doesNotContain("Office rent").doesNotContain("Liability insurance");
            assertNothingSecretIn(page);
        }
        assertThat(settings).contains("Same source, keep the list").contains("/settings/business-fixed-costs/old-list/keep").contains("Nothing stored yet.");
        assertThat(fixedCosts).contains("Answer in Settings").doesNotContain("/settings/business-fixed-costs/old-list/keep");
        assertThat(overview).contains("The business-fixed-costs source changed: the older list is set apart.").doesNotContain("Office rent")
                .doesNotContain("Liability insurance");
        assertNothingSecretIn(overview);
    }

    @Test
    void anEmptySetApartListHasItsOwnWording() throws Exception {
        jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of, source_fingerprint) values (1, '2026-11-26T12:00:00Z', ?)").param(EARLIER).update();

        String settings = get("/settings/sources").body();

        assertThat(settings).contains("The business-fixed-costs source changed; the list from the previous source, dated 26 November 2026, was empty and is set apart.");
        assertThat(get("/fixed-costs").body()).contains("was empty and is set apart.");
    }

    @Test
    void withNothingSetApartThereIsNoNoticeAndNoButton() throws Exception {
        assertThat(get("/settings/sources").body()).doesNotContain("are set apart").doesNotContain("Same source, keep the list");
        assertThat(get("/fixed-costs").body()).doesNotContain("are set apart");
        assertThat(get("/").body()).doesNotContain("the older list is set apart");
    }

    @Test
    void aListOfTheCurrentSourceShowsItsCostsAndNoNotice() throws Exception {
        earlierList();
        jdbc.sql("update business_fixed_costs_state set source_fingerprint = null").update();

        String fixedCosts = get("/fixed-costs").body();
        String overview = get("/").body();

        assertThat(fixedCosts).contains("Office rent").contains("Liability insurance").doesNotContain("are set apart");
        assertThat(overview).contains("Office rent").doesNotContain("the older list is set apart");
    }

    // ----- the fetch list

    @Test
    void theFetchListMarksOnlyTheFetchesOfThePreviousSource() throws Exception {
        earlierList();
        jdbc.sql("insert into business_fixed_costs_fetch (started_at, finished_at, trigger, outcome, as_of, stored) values "
                + "('2026-11-27T12:00:00Z', '2026-11-27T12:00:01Z', 'scheduled', 'ok', '2026-11-27T12:00:00Z', 0)").update();

        String settings = get("/settings/sources").body();

        assertThat(settings.split("from the previous source", -1).length - 1)
                .as("the notice says it once and the one stamped fetch is marked once").isEqualTo(2);
        assertNothingSecretIn(settings);
    }

    // ----- same source

    @Test
    void sameSourceBringsTheListBackAndASecondPostChangesNothing() throws Exception {
        earlierList();
        SOURCE.answerCosts(java.time.Instant.parse("2026-11-27T12:00:00Z"), FakeBusinessFixedCostsSource.cost("fc-1", "Office rent", 100_000, "monthly", THIS_MONTH),
                FakeBusinessFixedCostsSource.cost("fc-2", "Liability insurance", 123_456, "yearly", THIS_MONTH));
        int requests = SOURCE.requests().size();

        HttpResponse<String> kept = post("/settings/business-fixed-costs/old-list/keep");

        assertThat(kept.statusCode()).isEqualTo(302);
        assertThat(location(kept)).isEqualTo("/settings/sources?businessFixedCosts=kept#business-fixed-costs");
        String settings = get("/settings/sources?businessFixedCosts=kept").body();
        assertThat(settings).contains("The list is part of this source again.").doesNotContain("are set apart").doesNotContain("from the previous source");
        assertThat(get("/fixed-costs").body()).contains("Office rent").contains("Liability insurance").doesNotContain("are set apart");
        assertThat(get("/").body()).doesNotContain("the older list is set apart");

        assertThat(post("/settings/business-fixed-costs/old-list/keep").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select count(*) from business_fixed_cost").query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_state where source_fingerprint = ?").param(EARLIER).query(Long.class).single()).isZero();
        awaitFetchRecords(2); // the first answer started one fetch (issue #685), the second, with nothing set apart, none
        assertThat(SOURCE.requests()).hasSize(requests + 1);
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_fetch where trigger = 'user'").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from business_fixed_cost").query(Long.class).single()).isEqualTo(2L);
    }

    @Test
    void sameSourceStartsOneFetchWhoseFailureIsRecordedLikeAnyOther() throws Exception {
        earlierList();
        SOURCE.answer(500, "");

        post("/settings/business-fixed-costs/old-list/keep");

        awaitFetchRecords(2);
        assertThat(jdbc.sql("select outcome from business_fixed_costs_fetch where trigger = 'user'").query(String.class).single())
                .isNotEqualTo("ok");
        assertThat(jdbc.sql("select count(*) from business_fixed_cost").query(Long.class).single()).as("a failed fetch leaves the list").isEqualTo(2L);
    }

    @Test
    void anUnknownNoticeCodeInTheAddressIsIgnored() throws Exception {
        assertThat(get("/settings/sources?businessFixedCosts=%3Cscript%3E").body()).doesNotContain("<script>");
    }
}
