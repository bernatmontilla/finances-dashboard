package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import finances.sync.FakeBusinessFixedCostsSource;
import finances.testing.StaleSign;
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
 * The business-fixed-costs source on the pages (issue #175), through the real application on a temporary data folder and a fake source on
 * this machine: the settings section and its Test button, the sub-section of the fixed costs page, the line of the overview, the stale
 * mark, and that neither the address nor the token reaches a page. The steps build on each other, so they run in order. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BusinessFixedCostsPagesTest {

    private static final String TOKEN = "fictional-token-0123456789";
    private static final Path DATA = createTempDataFolder();
    private static final FakeBusinessFixedCostsSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final LocalDate TODAY = LocalDate.now();
    /** Later this month (or today): still to come and not overdue. */
    private static final String THIS_MONTH = TODAY.withDayOfMonth(TODAY.lengthOfMonth()).toString();
    /** Before today: still to come and overdue. */
    private static final String PASSED = TODAY.minusDays(3).toString();
    /** Next month: listed, but not still to come. */
    private static final String NEXT_MONTH = TODAY.plusMonths(1).withDayOfMonth(1).toString();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.business-fixed-costs.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            Path folder = Files.createTempDirectory("finances-test-business-fixed-costs");
            Files.createDirectories(folder.resolve("secrets"));
            Files.writeString(folder.resolve("secrets").resolve("business-fixed-costs-token"), TOKEN + "\n");
            return folder;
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

    @Autowired
    java.time.Clock clock;

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("")).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    /** Presses the Test button and reads the settings page it lands on. */
    private String test() throws Exception {
        HttpResponse<String> response = post("/settings/business-fixed-costs/test");
        assertThat(response.statusCode()).isEqualTo(302);
        return get(location(response)).body();
    }

    private static void assertNoSecretsIn(String page) {
        assertThat(page).doesNotContain(TOKEN).doesNotContain(SOURCE.url()).doesNotContain(FakeBusinessFixedCostsSource.PATH).doesNotContain("127.0.0.1");
    }

    private static String rent() {
        return FakeBusinessFixedCostsSource.cost("fc-1", "Office rent", 100000, "monthly", THIS_MONTH, "Example Landlord");
    }

    private static String insurance() {
        return FakeBusinessFixedCostsSource.cost("fc-2", "Liability insurance", 123456, "yearly", NEXT_MONTH);
    }

    private static String phone() {
        return FakeBusinessFixedCostsSource.cost("fc-3", "Business phone", 2500, "quarterly", PASSED, "Example Telecom");
    }

    @Test
    @Order(1)
    void beforeAnythingIsFetchedTheSectionSaysSoAndNoPageShowsTheSource() throws Exception {
        String empty = get("/settings/sources").body();
        assertThat(empty).contains("Business-fixed-costs source").contains("A source is configured (plain http).")
                .contains("A token file is in the data folder.").contains("Nothing stored yet.").contains("Not fetched yet.")
                .contains("Test the source").doesNotContain(StaleSign.SIGN);
        // Issue #851: the intro is behind the "?" like on the other source cards, not a paragraph of its own.
        assertThat(empty).contains("About Business-fixed-costs source").containsPattern("(?s)<details class=\"help\">.{0,300}<p>The fixed costs of the business, read from the bookkeeping tool.");
        assertNoSecretsIn(empty);
        assertThat(SOURCE.requests()).as("a page never calls the source").isEmpty();
        assertThat(get("/fixed-costs").body()).doesNotContain("From the bookkeeping tool");
        assertThat(get("/").body()).doesNotContain("bookkeeping tool)");
        assertThat(SOURCE.requests()).isEmpty();
    }

    @Test
    @Order(2)
    void aValidAnswerShowsTheCostsUnderTheBusinessGroupEvenWithNoFixedCostOfTheOwnersOwn() throws Exception {
        SOURCE.answerCosts(Instant.now().minusSeconds(3600), rent(), insurance(), phone());

        String settings = test();

        assertThat(settings).contains("The source answered and the list was applied.").contains("fetched").contains("3 fixed costs stored")
                .containsPattern("The list is as of</span>\\s*<details[^>]*>\\s*<summary>(today|yesterday)</summary>").doesNotContain(StaleSign.SIGN);
        assertNoSecretsIn(settings);
        assertThat(SOURCE.requests()).hasSize(1);
        assertThat(SOURCE.requests().getFirst().header("Authorization")).isEqualTo("Bearer " + TOKEN);

        String page = get("/fixed-costs").body();
        long perYear = 100000L * 12 + 123456 + 2500L * 4;
        assertThat(page).contains("id=\"scope-business\"").contains("id=\"business-fixed-costs\"").contains("From the bookkeeping tool")
                .contains("Office rent").contains("Liability insurance").contains("Business phone").contains("Example Landlord").contains("Example Telecom")
                .contains("€1,000.00").contains("€1,234.56").contains("€25.00").contains("every month").contains("every year").contains("every quarter")
                .contains("next due " + DateText.shortDate(LocalDate.parse(THIS_MONTH), LocalDate.now(clock))).contains("next due " + DateText.shortDate(LocalDate.parse(NEXT_MONTH), LocalDate.now(clock)))
                .contains("Per month: " + Money.eur(Math.ceilDiv(perYear, 12L)).format()).contains("Per year: " + Money.eur(perYear).format())
                .contains("already counted in Business available").containsPattern("The list is as of").doesNotContain(StaleSign.SIGN);
        assertThat(page).as("only the overdue one is marked").containsOnlyOnce("date passed, not marked as paid");
        assertNoSecretsIn(page);
        assertThat(page).as("the owner has no fixed cost, so the empty-state text of the page is not shown").doesNotContain("No fixed costs yet.");
    }

    @Test
    @Order(3)
    void theOverviewListsOnlyTheCostsStillToComeThisMonthWithTheirTotalAndAge() throws Exception {
        String page = get("/").body();

        assertThat(page).contains("id=\"business-fixed-costs-coming\"").contains("Business fixed costs still to come (bookkeeping tool): "
                + Money.eur(102500).format()).contains("Office rent").contains("Business phone").doesNotContain("Liability insurance")
                .contains("date passed, not marked as paid").contains("The list is as of").doesNotContain("No fixed costs or reservations are open.");
        assertNoSecretsIn(page);
    }

    @Test
    @Order(4)
    void aFailedFetchShowsTheStoredListAsStaleWithItsReasonOnBothPages() throws Exception {
        SOURCE.answer(500, "");

        String settings = test();

        assertThat(settings).contains("The answer could not be applied.").contains("failed: the source answered with a status other than 200");
        for (String path : new String[] {"/fixed-costs", "/"}) {
            String page = get(path).body();
            assertThat(page).as(path).contains(StaleSign.SIGN).contains("the source could not be used: the source answered with a status other than 200")
                    .contains("Office rent");
        }
        assertThat(get("/").body()).as("Today names the cause once, with where to fix it").containsOnlyOnce("id=\"stale-business-fixed-costs\"")
                .containsOnlyOnce("The business fixed-costs source is out of date.").contains("href=\"/settings/sources#business-fixed-costs\"");
    }

    @Test
    @Order(5)
    void aGoodAnswerClearsTheMarkAndAnOlderOneChangesNothing() throws Exception {
        SOURCE.answerCosts(Instant.now().minusSeconds(1800), rent(), insurance(), phone());
        assertThat(test()).doesNotContain(StaleSign.SIGN);
        assertThat(get("/fixed-costs").body()).doesNotContain(StaleSign.SIGN);

        SOURCE.answerCosts(Instant.now().minusSeconds(7200), FakeBusinessFixedCostsSource.cost("fc-9", "Other cost", 1, "monthly", THIS_MONTH));

        String settings = test();

        assertThat(settings).contains("a valid answer, but older than the stored list: nothing was changed");
        assertThat(get("/fixed-costs").body()).contains("Office rent").doesNotContain("Other cost");
    }

    @Test
    @Order(6)
    void syncNowStartsTheFetchOnItsOwnThread() throws Exception {
        int before = SOURCE.requests().size();

        HttpResponse<String> response = post("/sync");

        assertThat(response.statusCode()).isEqualTo(302);
        for (int i = 0; i < 100 && SOURCE.requests().size() == before; i++) {
            Thread.sleep(50);
        }
        assertThat(SOURCE.requests()).hasSizeGreaterThan(before);
    }

    @Test
    @Order(7)
    void aValidEmptyListTakesEverythingOfTheToolOffThePages() throws Exception {
        for (int i = 0; i < 100 && jdbc.sql("select count(*) from business_fixed_costs_fetch where trigger = 'user'").query(Integer.class).single() == 0; i++) {
            Thread.sleep(50);
        }
        SOURCE.answerCosts(Instant.now(), new String[0]);

        String settings = test();

        assertThat(settings).contains("fetched").contains("nothing stored").doesNotContain(StaleSign.SIGN);
        assertThat(get("/fixed-costs").body()).doesNotContain("From the bookkeeping tool").doesNotContain("Office rent");
        String overview = get("/").body();
        assertThat(overview).doesNotContain("bookkeeping tool)").contains("No fixed costs are left for this month.");
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).as("the owner's own fixed costs were never touched").isZero();
    }
}
