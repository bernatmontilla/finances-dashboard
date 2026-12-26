package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.AsOfBasis;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The two headline numbers and their build-up pages through the real application on a temporary data folder and a fake
 * after-tax source on this machine (issue #19): every state the issue names, that a build-up adds up to its headline to the
 * cent, that nothing ever shows the two numbers added together or an unknown as zero, and that a page never calls the source.
 * The state with no source configured is {@code AfterTaxNotConfiguredPagesTest}. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HeadlinePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    /**
     * Private 1,234.56 + 100.00 = 1,334.56 and business 12,345.00: their sum, 13,679.56, is *Yours in total* (issue #631), folded on the
     * overview and on no other page (it changes decision 19's "no page shows their sum").
     */
    private static final String SUM_OF_BOTH = "13,679.56";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-headline");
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
    AccountService accounts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Clock clock;

    private Instant now;

    /**
     * The moment {@code back} before {@code now}, but never before the start of today in {@code zone}: a value "a few minutes ago" stays on
     * today's date when the test runs just after midnight (#581). Without it two values meant for different days fall on the same one.
     */
    static Instant onToday(Instant now, ZoneId zone, Duration back) {
        Instant startOfToday = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        Instant moment = now.minus(back);
        return moment.isBefore(startOfToday) ? startOfToday : moment;
    }

    /** The calendar day {@code daysAgo} before {@code onToday(now, back)}: always a different date for a different {@code daysAgo}. */
    static Instant onDay(Instant now, ZoneId zone, int daysAgo, Duration back) {
        return onToday(now, zone, back).atZone(zone).minusDays(daysAgo).toInstant();
    }

    private Instant justNow() {
        return onToday(now, clock.getZone(), Duration.ofSeconds(600));
    }

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"after_tax_reserved", "after_tax_value", "after_tax_fetch", "sync_run", "bank_account",
                "bank_consent", "reservation", "transactions", "balance", "account", "business_available_day", "private_free_day"}) {
            jdbc.sql("delete from " + table).update();
        }
        now = Instant.now(clock);
        SOURCE.answer(FakeAfterTaxSource.valid(justNow()));
    }

    // ----- helpers

    private HttpResponse<String> response(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String get(String path) throws Exception {
        return response(path).body();
    }

    private void fetchAfterTax() throws Exception {
        HttpResponse<String> test = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/after-tax/test"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(test.statusCode()).isEqualTo(302);
    }

    private long account(String name, Scope scope, Kind kind, Long cents, int daysOld) {
        long id = accounts.addManual(name, scope, kind, null).id();
        if (cents != null) {
            accounts.addBalance(id, Money.eur(cents), LocalDate.now(clock).minusDays(daysOld));
        }
        return id;
    }

    private long account(String name, Scope scope, Kind kind, Long cents) {
        return account(name, scope, kind, cents, 0);
    }

    /** The fictional set: two private current accounts and a business current account, plus savings, investment and debt. */
    private void theUsualAccounts() {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, 123_456L);
        account("Second", Scope.PRIVATE, Kind.CURRENT, 10_000L);
        account("Rainy day", Scope.PRIVATE, Kind.SAVINGS, 777_700L);
        account("Shares", Scope.PRIVATE, Kind.INVESTMENT, 888_800L);
        account("Loan", Scope.PRIVATE, Kind.DEBT, 999_900L);
        account("Business current", Scope.BUSINESS, Kind.CURRENT, 987_654L);
    }

    /**
     * The part of the page that holds the headline with this title. On Today (issue #724) it is the main part of the headline block of that scope (the number,
     * its sentence, age and links, not the small figures beside it); the Business number is on {@code /?scope=business}, so the page of the right scope is
     * fetched when {@code page} is of another one. On a build-up page it is the old headline: up to the next headline or the end of the section.
     */
    private String headline(String page, String title) throws Exception {
        if (!page.contains("class=\"headline-block")) {
            int at = page.indexOf(">" + title + "<");
            assertThat(at).as("a headline titled " + title).isGreaterThanOrEqualTo(0);
            int start = page.lastIndexOf("<div class=\"headline\">", at);
            int next = page.indexOf("<div class=\"headline\">", at);
            int end = page.indexOf("</section>", at);
            return page.substring(start, next >= 0 && next < end ? next : end);
        }
        String source = page.contains("id=\"headline-title\">" + title + "<") ? page : get(BUSINESS.equals(title) ? "/?scope=business" : "/");
        return block(source, title);
    }

    private static String block(String page, String title) {
        int start = page.indexOf("<section class=\"headline-block");
        assertThat(start).as("the headline block").isGreaterThanOrEqualTo(0);
        String main = page.substring(start, page.indexOf("</section>", start));
        assertThat(main).as("a headline titled " + title).contains("id=\"headline-title\">" + title + "<");
        return main;
    }

    private static String amountOf(String headline) {
        Matcher amount = Pattern.compile("<p class=\"headline-(?:amount|number)[^\"]*\">.*?(-?€[\\d,.]+)<", Pattern.DOTALL).matcher(headline);
        assertThat(amount.find()).as("an amount in " + headline).isTrue();
        return amount.group(1);
    }

    private static String totalOf(String buildUp) {
        Matcher total = Pattern.compile("buildup-total\">.*?<strong[^>]*>(-?€[\\d,.]+)<", Pattern.DOTALL).matcher(buildUp);
        assertThat(total.find()).as("a total").isTrue();
        return total.group(1);
    }

    /** The headline block of *Yours in total* (issue #631), the third state of the scope switch on Today (issue #724). */
    private String yoursInTotal(String ignored) throws Exception {
        return block(get("/?scope=total"), "Yours in total");
    }

    private static final String PRIVATE = "Private free to spend";
    private static final String BUSINESS = "Business available";

    // ----- the five states of the issue

    @Test
    void everythingFreshShowsBothNumbersAgedAndUnmarked() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        String page = get("/");

        String priv = headline(page, PRIVATE);
        assertThat(amountOf(priv)).isEqualTo("€1,334.56");
        assertThat(priv).contains("as of ").contains("(today)").doesNotContain(StaleSign.SIGN).contains("href=\"/build-up/private\"");
        String business = headline(page, BUSINESS);
        assertThat(amountOf(business)).isEqualTo("€12,345.00");
        assertThat(business).containsPattern("\\((today|yesterday) \\d\\d:\\d\\d\\)").doesNotContain(StaleSign.SIGN)
                .contains("href=\"/build-up/business\"");
        assertThat(page.indexOf(PRIVATE)).as("the numbers come first").isLessThan(page.indexOf("Everyday"));
        assertThat(yoursInTotal(page)).contains(">" + "€" + SUM_OF_BOTH + "<");
    }

    @Test
    void oneStaleBankAccountMakesThePrivateNumberStaleAndNamesIt() throws Exception {
        long consent = jdbc.sql("""
                insert into bank_consent (bank_name, bank_country, psu_type, required_psu_headers, created_at, valid_until, status, status_changed_at)
                values ('Example Bank', 'NL', 'personal', '', ?, ?, 'authorized', ?) returning id
                """)
                .params(now.minus(30, ChronoUnit.DAYS).toString(), now.plus(90, ChronoUnit.DAYS).toString(), now.toString())
                .query(Long.class).single();
        Files.writeString(Files.createDirectories(DATA.resolve("secrets")).resolve("enable-banking-session-" + consent), "fictional-session");
        long bank = accounts.addFromBank("Bank Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        jdbc.sql("insert into bank_account (consent_id, uid, iban, currency, account_id, linked_at) values (?, 'uid-1', 'NL51XMPL0000000001', 'EUR', ?, ?)")
                .params(consent, bank, now.toString()).update();
        Instant failedAt = now.minus(2, ChronoUnit.HOURS);
        accounts.addBankBalance(bank, Money.eur(123_456), LocalDate.ofInstant(failedAt, clock.getZone()), "CLBD", failedAt, AsOfBasis.BANK_TIME);
        jdbc.sql("insert into sync_run (account_id, started_at, finished_at, trigger, headers_sent, outcome, reason) values (?, ?, ?, 'scheduled', 0, 'failed', 'rate_limited')")
                .params(bank, failedAt.toString(), failedAt.toString()).update();
        account("Second", Scope.PRIVATE, Kind.CURRENT, 10_000L);
        fetchAfterTax();

        String page = get("/");

        String priv = headline(page, PRIVATE);
        assertThat(amountOf(priv)).as("a stale account is still counted").isEqualTo("€1,334.56");
        assertThat(priv).as("only the mark, the cause is a need of its own").contains(StaleSign.SIGN).contains("Oldest part:").doesNotContain("Bank Everyday");
        String attention = page.substring(page.indexOf("id=\"attention\""));
        assertThat(attention).contains("Bank Everyday").contains("href=\"/accounts/" + jdbc.sql("select id from account where name = 'Bank Everyday'").query(Long.class).single() + "\"");
        assertThat(page).as("the reason is on the account's own row").contains("sync failed: the bank limits fetches, wait about six hours");
        assertThat(headline(page, BUSINESS)).doesNotContain(StaleSign.SIGN);
        assertThat(get("/build-up/private")).contains("Bank Everyday").contains(StaleSign.SIGN);
    }

    @Test
    void aFailingAfterTaxSourceMakesBusinessStaleWithTheReasonAndKeepsTheLastValue() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        SOURCE.answer(500, "");
        fetchAfterTax();

        String page = get("/");

        String business = headline(page, BUSINESS);
        assertThat(amountOf(business)).isEqualTo("€12,345.00");
        assertThat(business).as("only the mark: the cause is the need below").contains(StaleSign.SIGN).doesNotContain("After-tax available");
        String needs = get("/?scope=business");
        assertThat(needs.substring(needs.indexOf("id=\"stale-after-tax\""))).contains("the source could not be used: the source answered with a status other than 200");
        assertThat(headline(page, PRIVATE)).doesNotContain(StaleSign.SIGN);
    }

    @Test
    void withNoAccountsAtAllThePrivateNumberIsAReasonAndALinkNeverZero() throws Exception {
        fetchAfterTax();

        String page = get("/");

        String priv = headline(page, PRIVATE);
        assertThat(priv).contains("Not shown: there is no private current account yet.").contains("href=\"/accounts/new\"")
                .doesNotContain("headline-number");
        assertThat(page).doesNotContain("€0.00");
        assertThat(amountOf(headline(page, BUSINESS))).as("the business side is still there").isEqualTo("€12,345.00");
        assertThat(get("/build-up/private")).contains("Not shown: there is no private current account yet.").doesNotContain("€0.00");
    }

    @Test
    void beforeTheFirstFetchTheBusinessNumberIsAReasonNotZero() throws Exception {
        theUsualAccounts();

        String business = headline(get("/"), BUSINESS);

        assertThat(business).contains("Not shown: the after-tax source has not given a valid value yet.").contains("href=\"/settings/sources\"")
                .doesNotContain("headline-number").doesNotContain("€");
    }

    // ----- unknown is never zero; every edge has a behaviour

    @Test
    void anAccountWithoutABalanceHidesThePrivateNumberAndLinksToIt() throws Exception {
        long id = account("New account", Scope.PRIVATE, Kind.CURRENT, null);
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, 123_456L);

        String page = get("/");

        String priv = headline(page, PRIVATE);
        assertThat(priv).contains("these accounts have no balance yet").contains("href=\"/accounts/" + id + "\"").contains("New account")
                .doesNotContain("headline-number").doesNotContain("€1,234.56");
        assertThat(page).doesNotContain("€0.00");
    }

    @Test
    void anOverdraftIsCountedAndANegativeTotalIsShownAsSuchAndSaysSo() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, -1_234L);
        account("Second", Scope.PRIVATE, Kind.CURRENT, 10_000L);
        assertThat(amountOf(headline(get("/"), PRIVATE))).isEqualTo("€87.66");

        account("Third", Scope.PRIVATE, Kind.CURRENT, -20_000L);

        String priv = headline(get("/"), PRIVATE);
        assertThat(amountOf(priv)).isEqualTo("-€112.34");
        assertThat(priv).contains("Below zero");
    }

    @Test
    void aNegativeAfterTaxAmountIsShownAsNegative() throws Exception {
        SOURCE.answer(FakeAfterTaxSource.valid(justNow()).replace("1234500", "-10000").replace("2000000", "400000"));
        fetchAfterTax();

        String business = headline(get("/"), BUSINESS);

        assertThat(amountOf(business)).isEqualTo("-€100.00");
        assertThat(business).contains("Below zero");
    }

    @Test
    void anArchivedAccountAndTheOtherKindsAreInNeitherNumber() throws Exception {
        theUsualAccounts();
        long old = account("Old account", Scope.PRIVATE, Kind.CURRENT, 55_500L);
        accounts.archive(old);
        fetchAfterTax();

        assertThat(amountOf(headline(get("/"), PRIVATE))).isEqualTo("€1,334.56");
        String buildUp = get("/build-up/private");
        assertThat(buildUp).contains("Everyday").contains("Second").doesNotContain("Old account").doesNotContain("Rainy day")
                .doesNotContain("Shares").doesNotContain("Loan").doesNotContain("€7,777.00");
    }

    @Test
    void aSumThatDoesNotFitIsAReasonNotAWrappedAroundNumber() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, Long.MAX_VALUE / 2 + 1);
        account("Second", Scope.PRIVATE, Kind.CURRENT, Long.MAX_VALUE / 2 + 1);

        HttpResponse<String> overview = response("/");

        assertThat(overview.statusCode()).isEqualTo(200);
        assertThat(headline(overview.body(), PRIVATE)).contains("an amount is too large to add up exactly").doesNotContain("headline-number");
    }

    // ----- the build-up pages

    @Test
    void thePrivateBuildUpListsEveryCountedLineAndAddsUpToTheHeadlineToTheCent() throws Exception {
        theUsualAccounts();

        String page = get("/");
        String buildUp = get("/build-up/private");

        assertThat(buildUp).contains("Build-up of Private free to spend").contains("Everyday").contains("€1,234.56").contains("Second")
                .contains("€100.00").contains("No open reservations.").contains("(today)");
        assertThat(totalOf(buildUp)).isEqualTo(amountOf(headline(page, PRIVATE))).isEqualTo("€1,334.56");
        assertThat(buildUp).doesNotContain("Business current");
    }

    @Test
    void theBusinessBuildUpShowsTheAfterTaxLineWithGrossAndReservedAndSetsTheBusinessAccountsApart() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        String page = get("/");
        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("After-tax available").contains("€12,345.00").contains("Gross balance: €20,000.00")
                .contains("VAT").contains("€4,200.00").contains("Income tax").contains("€3,455.00").contains("No open reservations.")
                .containsPattern("\\((today|yesterday) \\d\\d:\\d\\d\\)").doesNotContain("not the available amount");
        assertThat(totalOf(buildUp)).isEqualTo(amountOf(headline(page, BUSINESS))).isEqualTo("€12,345.00");
        int notCounted = buildUp.indexOf("Not counted");
        assertThat(notCounted).as("a heading for what is listed but not counted").isGreaterThan(buildUp.indexOf("buildup-total"));
        assertThat(buildUp.substring(notCounted)).contains("Business current").contains("€9,876.54").contains("not part of Business available");
        assertThat(buildUp.substring(0, notCounted)).as("the business account is not part of the number").doesNotContain("€9,876.54");
    }

    private void receive(int daysAgo, long cents) throws Exception {
        SOURCE.answer(FakeAfterTaxSource.available(onDay(now, clock.getZone(), daysAgo, Duration.ofSeconds(60)), cents));
        fetchAfterTax();
    }

    @Test
    void theBusinessBuildUpChartsTheAfterTaxHistoryWithItsCaptionAndGapNote() throws Exception {
        theUsualAccounts();
        receive(3, 1_000_000);
        receive(2, 1_100_000);
        receive(0, 1_200_000);

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("After-tax available over time").contains("<svg").contains("class=\"line-chart\"")
                .contains("aria-label=\"After-tax available over time, as a line chart\"")
                .contains("lowest €10,000.00, highest €12,000.00").contains("A break in the line means no current balance")
                .doesNotContain("A chart needs values from two different days.").doesNotContain("style=").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(buildUp.indexOf("<svg")).isGreaterThan(buildUp.indexOf("After-tax available over time"));
    }

    @Test
    void theAfterTaxChartBreaksWhereNoCurrentValueWasKnownAndNeverDrawsAZero() throws Exception {
        theUsualAccounts();
        receive(10, 1_000_000);
        receive(9, 1_000_000);
        receive(0, 1_200_000);

        String buildUp = get("/build-up/business");
        String chart = buildUp.substring(buildUp.indexOf("<figure"), buildUp.indexOf("</figure>"));

        assertThat(chart.split("<path ", -1).length - 1).as("two separate lines").isEqualTo(2);
        assertThat(chart).doesNotContain("chart-zero").contains("lowest €10,000.00");
    }

    @Test
    void aStaleAfterTaxValueIsNotCarriedOnToTodayInTheChart() throws Exception {
        theUsualAccounts();
        receive(2, 1_000_000);
        receive(1, 1_100_000);
        String fresh = get("/build-up/business");
        SOURCE.answer(500, "");
        fetchAfterTax();

        String failed = get("/build-up/business");

        String today = DateText.longDate(LocalDate.now(clock));
        assertThat(fresh).contains("to " + today + ":");
        assertThat(failed).contains(StaleSign.SIGN).doesNotContain("to " + today + ":").contains("A break in the line");
    }

    @Test
    void aNegativeAfterTaxValueInTheHistoryDrawsTheZeroLine() throws Exception {
        theUsualAccounts();
        receive(2, -10_000);
        receive(1, 50_000);

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("chart-zero").contains("lowest -\u2060€100.00");
    }

    @Test
    void aMismatchedAfterTaxValueIsChartedAtItsAvailableAmount() throws Exception {
        theUsualAccounts();
        receive(1, 100_000);
        SOURCE.answer(FakeAfterTaxSource.valid(justNow()).replace("1234500", "1234501"));
        fetchAfterTax();

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("The gross balance minus what is reserved is not the available amount.")
                .contains("lowest €1,000.00, highest €12,345.01");
    }

    @Test
    void valuesMeantForDifferentDaysStayOnDifferentDaysAtAnyTimeOfDay() {
        // #581: "ten minutes ago" crossed midnight in the first ten minutes of the day and met "yesterday". Every minute of two
        // days, in UTC and in a zone with an offset: today's value is on today's date and yesterday's on the day before.
        for (ZoneId zone : new ZoneId[] {ZoneId.of("UTC"), ZoneId.of("Europe/Amsterdam")}) {
            Instant moment = Instant.parse("2026-12-04T00:00:00Z");
            for (int minute = 0; minute < 2 * 24 * 60; minute++, moment = moment.plusSeconds(60)) {
                LocalDate today = moment.atZone(zone).toLocalDate();
                assertThat(onToday(moment, zone, Duration.ofSeconds(600)).atZone(zone).toLocalDate()).as("today's value at %s in %s", moment, zone).isEqualTo(today);
                assertThat(onDay(moment, zone, 0, Duration.ofSeconds(60)).atZone(zone).toLocalDate()).as("today at %s in %s", moment, zone).isEqualTo(today);
                assertThat(onDay(moment, zone, 1, Duration.ofSeconds(60)).atZone(zone).toLocalDate()).as("yesterday at %s in %s", moment, zone).isEqualTo(today.minusDays(1));
                assertThat(onToday(moment, zone, Duration.ofSeconds(600))).as("never in the future").isBeforeOrEqualTo(moment);
            }
        }
        Instant justAfterMidnight = Instant.parse("2026-12-05T00:03:00Z");
        assertThat(onToday(justAfterMidnight, ZoneId.of("UTC"), Duration.ofSeconds(600))).isEqualTo(Instant.parse("2026-12-05T00:00:00Z"));
    }

    @Test
    void withValuesFromOnlyOneDayTheBusinessBuildUpSaysAChartNeedsTwoAndDrawsNone() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("After-tax available over time").contains("A chart needs values from two different days.")
                .doesNotContain("<svg");
    }

    @Test
    void withoutAValueTheBusinessBuildUpShowsNoChartAndNoNotEnoughLine() throws Exception {
        theUsualAccounts();

        String buildUp = get("/build-up/business");

        assertThat(buildUp).doesNotContain("After-tax available over time").doesNotContain("A chart needs values from two different days.")
                .doesNotContain("<svg");
    }

    @Test
    void thePrivateBuildUpNeverShowsTheAfterTaxChart() throws Exception {
        theUsualAccounts();
        receive(2, 1_000_000);
        receive(0, 1_200_000);

        String buildUp = get("/build-up/private");

        assertThat(buildUp).doesNotContain("After-tax available over time").doesNotContain("<svg");
    }

    @Test
    void aGrossThatDoesNotAddUpShowsTheWarningInTheBuildUp() throws Exception {
        SOURCE.answer(FakeAfterTaxSource.valid(justNow()).replace("1234500", "1234501"));
        fetchAfterTax();

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("€12,345.01").contains("The gross balance minus what is reserved is not the available amount.");
    }

    @Test
    void aBusinessBuildUpWithoutAValueStillSetsTheBusinessAccountsApartAndShowsNoAmountForTheNumber() throws Exception {
        account("Business current", Scope.BUSINESS, Kind.CURRENT, 987_654L);

        String buildUp = get("/build-up/business");

        assertThat(buildUp).contains("Not shown: the after-tax source has not given a valid value yet.").doesNotContain("buildup-total");
        assertThat(buildUp.substring(buildUp.indexOf("Not counted"))).contains("€9,876.54");
    }

    @Test
    void aStaleBusinessAccountLeavesBusinessAvailableUnmarked() throws Exception {
        account("Business current", Scope.BUSINESS, Kind.CURRENT, 987_654L, 60);
        fetchAfterTax();

        String buildUp = get("/build-up/business");

        assertThat(headline(get("/"), BUSINESS)).doesNotContain(StaleSign.SIGN);
        assertThat(buildUp.substring(buildUp.indexOf("Not counted"))).contains(StaleSign.SIGN).contains("not updated for 60 days");
        assertThat(headline(buildUp, BUSINESS)).doesNotContain(StaleSign.SIGN);
    }

    @Test
    void anUnknownNumberIsNotFound() throws Exception {
        assertThat(response("/build-up/other").statusCode()).isEqualTo(404);
        assertThat(response("/build-up/").statusCode()).isNotEqualTo(200);
    }

    // ----- what must never happen

    @Test
    void noPageButTheOverviewShowsTheTwoNumbersAddedTogether() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        for (String path : List.of("/build-up/private", "/build-up/business", "/accounts", "/settings/sources")) {
            assertThat(get(path)).as(path).doesNotContain(SUM_OF_BOTH).doesNotContain("13679.56").doesNotContain("1367956");
        }
    }

    // ----- Yours in total (issue #631)

    @Test
    void yoursInTotalIsFoldedBelowTheTwoNumbersAndOpensToBothPartsWithTheirAge() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        String page = get("/");

        String fold = yoursInTotal(page);
        assertThat(page).as("the private state does not show the sum").doesNotContain("€13,679.56");
        assertThat(page).containsOnlyOnce("aria-current=\"true\"").containsPattern("aria-current=\"true\"[^>]*>Private</a>");
        assertThat(fold).contains("Yours in total").contains("€13,679.56").contains("Oldest part:").doesNotContain(StaleSign.SIGN)
                .doesNotContain("Not shown");
        assertThat(fold).contains("href=\"/build-up/private\"").contains("href=\"/build-up/business\"");
        assertThat(fold).contains("as of ");
        assertThat(amountOf(headline(page, BUSINESS))).as("the headline numbers themselves are unchanged").isEqualTo("€12,345.00");
    }

    @Test
    void yoursInTotalIsNotShownWithoutTheBusinessNumberAndSaysWhyNeverAPartialSum() throws Exception {
        theUsualAccounts();

        String fold = yoursInTotal(get("/"));

        assertThat(fold).contains("Yours in total").contains("Not shown: it needs both numbers")
                .contains("Not shown: the after-tax source has not given a valid value yet.").doesNotContain("yours-total-amount")
                .doesNotContain("€13,679.56").doesNotContain("€1,334.56").contains("href=\"/settings/sources\"");
    }

    @Test
    void yoursInTotalIsNotShownWithoutAPrivateNumberEither() throws Exception {
        fetchAfterTax();

        String fold = yoursInTotal(get("/"));

        assertThat(fold).contains("Not shown: there is no private current account yet.").contains("href=\"/accounts/new\"")
                .doesNotContain("yours-total-amount").doesNotContain("€12,345.00");
    }

    @Test
    void yoursInTotalIsStaleWhenAPartIsAndNamesWhich() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        SOURCE.answer(500, "");
        fetchAfterTax();

        String fold = yoursInTotal(get("/"));

        assertThat(fold).contains("€13,679.56").contains(StaleSign.SIGN).doesNotContain("This total rests on a figure that may be out of date");
        assertThat(fold).as("no list of parts: the cause is the need of its own").doesNotContain("Everyday").doesNotContain("After-tax available");
        assertThat(get("/?scope=total")).containsOnlyOnce("id=\"stale-after-tax\"");
    }

    @Test
    void aNegativeYoursInTotalStaysNegativeAndSaysBelowZero() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, -2_000_000L);
        SOURCE.answer(FakeAfterTaxSource.valid(justNow()));
        fetchAfterTax();

        String fold = yoursInTotal(get("/"));

        assertThat(fold).contains("-€7,655.00").contains("Below zero");
    }

    @Test
    void yoursInTotalIsOnlyOnTheOverview() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        for (String path : List.of("/build-up/private", "/build-up/business", "/accounts", "/settings/sources", "/forecast", "/wealth")) {
            assertThat(get(path)).as(path).doesNotContain("Yours in total");
        }
    }

    @Test
    void loadingThePagesNeverCallsTheSource() throws Exception {
        theUsualAccounts();
        int before = SOURCE.requests().size();

        get("/");
        get("/build-up/private");
        get("/build-up/business");
        get("/settings/sources");

        assertThat(SOURCE.requests()).hasSize(before);
    }

    @Test
    void neitherTheAddressNorTheAfterTaxSourceTextLeaksIntoTheHeadlines() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        for (String path : List.of("/", "/build-up/business")) {
            assertThat(get(path)).as(path).doesNotContain(SOURCE.url()).doesNotContain(FakeAfterTaxSource.PATH).doesNotContain("127.0.0.1");
        }
    }

    // ----- gross balance and reserved over time (issue #277)

    private void receiveGross(int daysAgo, long available, long gross, long... reservedLines) throws Exception {
        StringBuilder reserved = new StringBuilder();
        for (int i = 0; i < reservedLines.length; i++) {
            reserved.append(i == 0 ? "" : ",").append("{\"label\": \"Line ").append(i + 1).append("\", \"amount_cents\": ").append(reservedLines[i]).append('}');
        }
        Instant asOf = now.minus(java.time.Duration.ofDays(daysAgo)).minusSeconds(60);
        SOURCE.answer("{\"contract_version\": 1, \"as_of\": \"" + asOf + "\", \"currency\": \"EUR\", \"available_cents\": " + available
                + ", \"gross_balance_cents\": " + gross + (reservedLines.length == 0 ? "" : ", \"reserved\": [" + reserved + "]") + "}");
        fetchAfterTax();
    }

    private static String grossSection(String page) {
        int start = page.indexOf("id=\"buildup-gross-history\"");
        assertThat(start).as("the gross balance section").isPositive();
        return page.substring(start, page.indexOf("</div>", page.indexOf("</figure>", start)));
    }

    @Test
    void theBusinessBuildUpChartsTheGrossBalanceAndWhatWasHeldBackOverTime() throws Exception {
        theUsualAccounts();
        receiveGross(3, 1_000_000, 1_500_000, 300_000, 200_000);
        receiveGross(2, 1_050_000, 1_600_000, 300_000, 250_000);
        receiveGross(0, 1_100_000, 1_700_000, 350_000, 250_000);

        String section = grossSection(get("/build-up/business"));

        assertThat(section).contains("Gross balance and reserved over time").contains("class=\"line-chart\"").contains("class=\"put-in\"")
                .contains("aria-label=\"Gross balance and reserved over time, as a line chart\"")
                .contains("lowest €15,000.00, highest €17,000.00").contains("Solid line: gross balance. Dashed line: reserved.")
                .contains("<th scope=\"col\">Reserved</th>").contains("€6,000.00").contains("reserved €5,000.00")
                .doesNotContain("put in").doesNotContain("style=");
    }

    @Test
    void aDayWithoutReservedLinesIsABreakInTheReservedLineNeverZero() throws Exception {
        theUsualAccounts();
        receiveGross(6, 1_000_000, 1_500_000, 300_000, 200_000);
        receiveGross(5, 1_000_000, 1_500_000);
        receiveGross(4, 1_000_000, 1_500_000);
        receiveGross(3, 1_000_000, 1_500_000, 400_000);

        String section = grossSection(get("/build-up/business"));

        assertThat(section).contains("class=\"put-in\"").contains("no current balance").doesNotContain("chart-zero");
        assertThat(section.split("class=\"put-in\"", -1).length - 1).as("the reserved line is broken in two").isEqualTo(2);
    }

    @Test
    void aOneDayGapInTheGrossAndReservedChartIsABreakNotTheDayBeforeCarriedOver() throws Exception {
        theUsualAccounts();
        receiveGross(4, 1_000_000, 1_500_000, 300_000, 200_000);
        receiveGross(3, 1_000_000, 1_500_000);
        receiveGross(2, 1_000_000, 1_500_000, 400_000);
        receiveGross(0, 1_000_000, 1_500_000, 400_000);

        String section = grossSection(get("/build-up/business"));

        assertThat(section.split("class=\"put-in\"", -1).length - 1).as("the reserved line is broken in two at the day without lines").isEqualTo(2);
    }

    private static long solidPaths(String section) {
        return java.util.regex.Pattern.compile("<path (?!class)").matcher(section).results().count();
    }

    @Test
    void aOneDayGapInTheGrossLineIsABreakToo() throws Exception {
        theUsualAccounts();
        receiveGross(4, 1_000_000, 1_500_000, 300_000);
        receive(3, 1_000_000);
        receiveGross(2, 1_000_000, 1_500_000, 300_000);
        receiveGross(0, 1_000_000, 1_500_000, 300_000);

        String section = grossSection(get("/build-up/business"));

        assertThat(solidPaths(section)).as("the gross line is broken in two at the day without a gross balance").isEqualTo(2);
    }

    @Test
    void aDayWithoutAGrossBalanceAfterTheLastOneIsNotCoveredByTheDayBefore() throws Exception {
        theUsualAccounts();
        receiveGross(4, 1_000_000, 1_500_000, 300_000);
        receiveGross(3, 1_000_000, 1_500_000, 300_000);
        receive(0, 1_000_000);

        String section = grossSection(get("/build-up/business"));

        java.time.LocalDate lastWithGross = java.time.LocalDate.now(clock).minusDays(3);
        assertThat(section).as("the line ends on its own last day, not carried over the day without a gross balance")
                .contains("From " + DateText.longDate(lastWithGross.minusDays(1)) + " to " + DateText.longDate(lastWithGross) + ":");
    }

    @Test
    void withoutAGrossBalanceThereIsNoGrossChartAndOneDayIsSaidToBeTooFew() throws Exception {
        theUsualAccounts();
        receive(2, 1_000_000);
        receive(0, 1_100_000);
        assertThat(get("/build-up/business")).doesNotContain("buildup-gross-history").doesNotContain("Gross balance and reserved over time");

        receiveGross(0, 1_200_000, 1_700_000, 300_000);
        String page = get("/build-up/business");
        assertThat(page).contains("Gross balance and reserved over time").contains("A chart needs a gross balance from two different days.");
    }

    // ----- Business available over time (issue #276)

    private void day(int daysAgo, long cents, boolean stale) {
        jdbc.sql("insert into business_available_day values (?, ?, 0, ?, ?)")
                .params(LocalDate.now(clock).minusDays(daysAgo).toString(), cents, stale ? 1 : 0, now.toString()).update();
    }

    private String availableHistory(String buildUp) {
        int at = buildUp.indexOf("id=\"buildup-available-history\"");
        assertThat(at).as("the section").isGreaterThanOrEqualTo(0);
        int end = buildUp.indexOf("</div>", at);
        // The picture with its scale is a box of its own inside the section.
        return buildUp.substring(at, buildUp.substring(at, end).contains("class=\"chart-plot\"") ? buildUp.indexOf("</div>", end + 1) : end);
    }

    private int storedDays() {
        return jdbc.sql("select count(*) from business_available_day").query(Integer.class).single();
    }

    @Test
    void withoutARecordedDayTheBusinessBuildUpSaysRecordingStartsWithTheNextDailyRunAndDrawsNoChart() throws Exception {
        theUsualAccounts();
        fetchAfterTax();

        String section = availableHistory(get("/build-up/business"));

        assertThat(section).contains("Business available over time").contains("recorded once a day from the next daily run").doesNotContain("<svg");
    }

    @Test
    void oneRecordedDayGivesTheNotEnoughSentenceWithItsStartDate() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        day(1, 1_200_000, false);

        String section = availableHistory(get("/build-up/business"));

        assertThat(section).contains("A chart needs Business available from two different days.")
                .contains("started on " + DateText.longDate(LocalDate.now(clock).minusDays(1))).doesNotContain("<svg");
    }

    @Test
    void severalRecordedDaysAreChartedWithABreakWhereADayIsMissingAndTheStartDateNamed() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        day(6, 1_000_000, false);
        day(5, 1_100_000, false);
        day(3, 1_200_000, false);
        int before = storedDays();

        String buildUp = get("/build-up/business");
        String section = availableHistory(buildUp);

        assertThat(section).contains("aria-label=\"Business available over time, as a line chart\"");
        assertThat(section).contains("<svg").contains("Recording started on " + DateText.longDate(LocalDate.now(clock).minusDays(6)))
                .contains("not guessed from the reservations of today").contains("lowest €10,000.00, highest €12,000.00").doesNotContain("chart-zero");
        // Issue #598 adds the dashed reserved line (here 0 every day), so the scale reaches 0 and the paths are counted by kind.
        assertThat(solidPaths(section)).as("two separate lines: a break where a day has no record").isEqualTo(2);
        assertThat(storedDays()).as("a GET records nothing").isEqualTo(before);
    }

    @Test
    void aStaleDayIsABreakAndTheLineEndsOnTheNewestDayThatWasNotStale() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        day(4, 1_000_000, false);
        day(3, 1_050_000, false);
        day(2, 9_900_000, true);
        day(1, 1_100_000, false);
        day(0, 8_800_000, true);

        String section = availableHistory(get("/build-up/business"));

        assertThat(section).contains("<svg").doesNotContain("99,000.00").doesNotContain("88,000.00").contains("lowest €10,000.00, highest €11,000.00");
        assertThat(section).contains("to " + DateText.longDate(LocalDate.now(clock).minusDays(1)) + ":");
        assertThat(solidPaths(section)).isEqualTo(2);
    }

    @Test
    void theSectionIsAbsentWithoutAnAfterTaxValueAndOnThePrivateBuildUp() throws Exception {
        theUsualAccounts();
        day(2, 1_000_000, false);
        day(1, 1_100_000, false);

        assertThat(get("/build-up/business")).doesNotContain("Business available over time");
        fetchAfterTax();
        assertThat(get("/build-up/private")).doesNotContain("Business available over time");
    }

    @Test
    void aSuccessfulReservationChangeRecordsTodayAndARefusedOneRecordsNothing() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        String due = LocalDate.now(clock).plusDays(30).toString();

        HttpResponse<String> refused = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("name=&scope=business&amount=300.00&due=" + due)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(storedDays()).isZero();

        HttpResponse<String> created = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("name=Example+Telecom+bundle&scope=business&amount=300.00&reserved=100.00&due=" + due))
                .build(), HttpResponse.BodyHandlers.ofString());

        assertThat(created.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select available_cents, reserved_cents, stale from business_available_day where day = ?")
                .param(LocalDate.now(clock).toString()).query().singleRow())
                .containsEntry("available_cents", 1_224_500).containsEntry("reserved_cents", 10_000).containsEntry("stale", 0);
    }

    @Test
    void everyOtherSuccessfulReservationChangeRecordsTodayToo() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        String due = LocalDate.now(clock).plusDays(30).toString();
        formPost("/reservations", "name=Example+Telecom+bundle&scope=business&amount=300.00&reserved=100.00&due=" + due);
        long id = jdbc.sql("select id from reservation").query(Long.class).single();
        String[][] changes = {
            {"/reservations/" + id, "name=Example+Telecom+bundle&scope=business&amount=400.00&due=" + due},
            {"/reservations/" + id + "/reserved", "reserved=150.00"},
            {"/reservations/" + id + "/close", ""},
            {"/reservations/" + id + "/reopen", ""},
            {"/reservations/" + id + "/remove", ""}};
        for (String[] change : changes) {
            jdbc.sql("delete from business_available_day").update();
            assertThat(formPost(change[0], change[1])).as(change[0]).isEqualTo(302);
            assertThat(storedDays()).as("a row of today after " + change[0]).isEqualTo(1);
        }
        assertThat(jdbc.sql("select reserved_cents from business_available_day").query(Long.class).single()).as("nothing is reserved after the removal").isZero();
    }

    // ----- Private free to spend over time (issue #601)

    private void privateDay(int daysAgo, long cents, boolean stale) {
        jdbc.sql("insert into private_free_day values (?, ?, 0, ?, ?)")
                .params(LocalDate.now(clock).minusDays(daysAgo).toString(), cents, stale ? 1 : 0, now.toString()).update();
    }

    private int storedPrivateDays() {
        return jdbc.sql("select count(*) from private_free_day").query(Integer.class).single();
    }

    @Test
    void withoutARecordedDayThePrivateBuildUpSaysRecordingStartsWithTheNextDailyRunAndDrawsNoChart() throws Exception {
        theUsualAccounts();

        String section = availableHistory(get("/build-up/private"));

        assertThat(section).contains("Private free to spend over time").contains("recorded once a day from the next daily run")
                .doesNotContain("<svg").doesNotContain("Business available");
    }

    @Test
    void onePrivateDayGivesTheNotEnoughSentenceAndSeveralDaysAChartWithABreakAtAStaleDay() throws Exception {
        theUsualAccounts();
        privateDay(1, 130_000, false);

        String one = availableHistory(get("/build-up/private"));

        assertThat(one).contains("A chart needs Private free to spend from two different days.")
                .contains("started on " + DateText.longDate(LocalDate.now(clock).minusDays(1))).doesNotContain("<svg");

        privateDay(6, 120_000, false);
        privateDay(5, 121_000, false);
        privateDay(4, 125_000, true);
        privateDay(3, 126_000, false);
        privateDay(2, 128_000, false);
        String several = get("/build-up/private");
        String chart = several.substring(several.indexOf("id=\"buildup-available-history\""));
        chart = chart.substring(chart.indexOf("<figure"), chart.indexOf("</figure>"));

        assertThat(chart).contains("class=\"line-chart\"").contains("aria-label=\"Private free to spend over time, as a line chart\"")
                .contains("lowest €1,200.00, highest €1,300.00").doesNotContain("style=");
        assertThat(solidPaths(chart)).as("the stale day is a break: two lines").isEqualTo(2);
        assertThat(several).contains("Private free to spend over time").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(several.indexOf("<svg")).isGreaterThan(several.indexOf("Private free to spend over time"));
    }

    @Test
    void thePrivateHistoryIsOnlyOnThePrivateBuildUpAndTheBusinessOneOnlyOnTheBusinessBuildUp() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        privateDay(2, 130_000, false);
        day(2, 1_200_000, false);

        String privatePage = get("/build-up/private");
        String businessPage = get("/build-up/business");

        assertThat(privatePage).contains("Private free to spend over time").doesNotContain("Business available over time");
        assertThat(businessPage).contains("Business available over time").doesNotContain("Private free to spend over time");
        assertThat(get("/")).doesNotContain("over time");
    }

    @Test
    void withoutAPrivateNumberThePrivateBuildUpShowsNoHistory() throws Exception {
        privateDay(2, 130_000, false);

        assertThat(get("/build-up/private")).doesNotContain("Private free to spend over time");
    }

    @Test
    void everySuccessfulReservationChangeRecordsPrivateFreeToSpendForAPrivateReservationAndRefusedOnesRecordNothing() throws Exception {
        theUsualAccounts();
        String due = LocalDate.now(clock).plusDays(30).toString();

        assertThat(formPost("/reservations", "name=&scope=private&amount=300.00&due=" + due)).isEqualTo(400);
        assertThat(storedPrivateDays()).isZero();

        assertThat(formPost("/reservations", "name=Example+Insurance+premium&scope=private&amount=300.00&reserved=100.00&due=" + due)).isEqualTo(302);
        assertThat(jdbc.sql("select free_cents, reserved_cents, stale from private_free_day where day = ?")
                .param(LocalDate.now(clock).toString()).query().singleRow())
                .containsEntry("free_cents", 123_456).containsEntry("reserved_cents", 10_000).containsEntry("stale", 0);
        long id = jdbc.sql("select id from reservation").query(Long.class).single();
        String[][] changes = {
            {"/reservations/" + id, "name=Example+Insurance+premium&scope=private&amount=400.00&due=" + due},
            {"/reservations/" + id + "/reserved", "reserved=150.00"},
            {"/reservations/" + id + "/close", ""},
            {"/reservations/" + id + "/reopen", ""},
            {"/reservations/" + id + "/remove", ""}};
        for (String[] change : changes) {
            jdbc.sql("delete from private_free_day").update();
            assertThat(formPost(change[0], change[1])).as(change[0]).isEqualTo(302);
            assertThat(storedPrivateDays()).as("a row of today after " + change[0]).isEqualTo(1);
        }
        assertThat(jdbc.sql("select reserved_cents from private_free_day").query(Long.class).single()).as("nothing is reserved after the removal").isZero();
    }

    // ----- the reserved amount on the Business available history (issue #598)

    private void dayReserved(int daysAgo, long cents, long reserved, boolean stale) {
        jdbc.sql("insert into business_available_day values (?, ?, ?, ?, ?)")
                .params(LocalDate.now(clock).minusDays(daysAgo).toString(), cents, reserved, stale ? 1 : 0, now.toString()).update();
    }

    @Test
    void theBusinessAvailableChartDrawsTheReservedAmountAsADashedLineWithItsOwnWordsAndAColumn() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        dayReserved(3, 1_000_000, 20_000, false);
        dayReserved(2, 1_010_000, 20_000, false);
        dayReserved(1, 990_000, 30_000, false);

        String section = availableHistory(get("/build-up/business"));

        assertThat(section).contains("class=\"put-in\"").contains("Solid line: Business available. Dashed line: the amount reserved that day")
                .doesNotContain("gross balance").doesNotContain("amount put in");
        assertThat(section).contains("<th scope=\"col\">Reserved</th>").contains("reserved €200.00").contains("reserved €300.00")
                .contains("lowest €9,900.00, highest €10,100.00");
        assertThat(solidPaths(section)).isEqualTo(1);
    }

    @Test
    void aStaleDayBreaksTheReservedLineWhereItBreaksTheAvailableLine() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        dayReserved(6, 1_000_000, 20_000, false);
        dayReserved(5, 1_010_000, 20_000, false);
        dayReserved(4, 900_000, 90_000, true);
        dayReserved(3, 1_020_000, 25_000, false);
        dayReserved(2, 1_030_000, 25_000, false);

        String section = availableHistory(get("/build-up/business"));

        assertThat(solidPaths(section)).as("two solid lines").isEqualTo(2);
        assertThat(java.util.regex.Pattern.compile("<path class=\"put-in\"").matcher(section).results().count()).as("two dashed lines").isEqualTo(2);
        assertThat(section).doesNotContain("900.00").doesNotContain("9,000.00");
    }

    /** Issue #666: the same as #598 for Private free to spend, with the private words. */
    private void privateDayReserved(int daysAgo, long cents, long reserved, boolean stale) {
        jdbc.sql("insert into private_free_day values (?, ?, ?, ?, ?)")
                .params(LocalDate.now(clock).minusDays(daysAgo).toString(), cents, reserved, stale ? 1 : 0, now.toString()).update();
    }

    @Test
    void thePrivateHistoryChartDrawsTheReservedAmountAsADashedLineWithItsOwnWordsAndAColumn() throws Exception {
        theUsualAccounts();
        privateDayReserved(3, 120_000, 20_000, false);
        privateDayReserved(2, 125_000, 20_000, false);
        privateDayReserved(1, 110_000, 30_000, false);

        String section = availableHistory(get("/build-up/private"));

        assertThat(section).contains("class=\"put-in\"").contains("Solid line: Private free to spend. Dashed line: the amount reserved that day")
                .doesNotContain("Business available").doesNotContain("gross balance").doesNotContain("amount put in");
        assertThat(section).contains("<th scope=\"col\">Reserved</th>").contains("reserved €200.00").contains("reserved €300.00")
                .contains("lowest €1,100.00, highest €1,250.00");
        assertThat(solidPaths(section)).isEqualTo(1);
    }

    @Test
    void aStaleDayBreaksThePrivateReservedLineWhereItBreaksTheFreeToSpendLine() throws Exception {
        theUsualAccounts();
        privateDayReserved(6, 120_000, 20_000, false);
        privateDayReserved(5, 125_000, 20_000, false);
        privateDayReserved(4, 90_000, 90_000, true);
        privateDayReserved(3, 130_000, 25_000, false);
        privateDayReserved(2, 135_000, 25_000, false);

        String section = availableHistory(get("/build-up/private"));

        assertThat(solidPaths(section)).as("two solid lines").isEqualTo(2);
        assertThat(java.util.regex.Pattern.compile("<path class=\"put-in\"").matcher(section).results().count()).as("two dashed lines").isEqualTo(2);
        assertThat(section).doesNotContain("900.00");
    }

    @Test
    void theBusinessChartKeepsItsOwnWordsNextToThePrivateOne() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        dayReserved(3, 1_000_000, 20_000, false);
        dayReserved(2, 1_010_000, 20_000, false);

        assertThat(availableHistory(get("/build-up/business"))).contains("Solid line: Business available.").doesNotContain("Private free to spend");
    }

    // ----- every way a reservation is closed records the day (issue #600)

    /** A booked payment of {@code cents} from the business current account, as a bank sync or an import would leave it. */
    private long businessPayment(String reference, long cents) {
        long business = jdbc.sql("select id from account where scope = 'business' and kind = 'current'").query(Long.class).single();
        return jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, counterparty_name, description, status, source, fingerprint, "
                + "occurrence, reference, raw, first_seen_at, last_seen_at) values (?, ?, ?, 'Example Telecom', 'Fictional payment', 'booked', 'csv', ?, 1, ?, "
                + "'raw line', ?, ?) returning id")
                .params(business, LocalDate.now(clock).minusDays(1).toString(), -cents, "f" + reference, reference, now.toString(), now.toString())
                .query(Long.class).single();
    }

    private Map<String, Object> todaysBusinessRow() {
        return jdbc.sql("select available_cents, reserved_cents, stale from business_available_day where day = ?")
                .param(LocalDate.now(clock).toString()).query().singleRow();
    }

    @Test
    void closingAReservationAgainstAPaymentRecordsBusinessAvailableLikeEveryOtherWayOfClosingIt() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        String due = LocalDate.now(clock).plusDays(30).toString();
        formPost("/reservations", "name=Example+Telecom+bundle&scope=business&amount=300.00&reserved=100.00&due=" + due);
        long id = jdbc.sql("select id from reservation").query(Long.class).single();
        long payment = businessPayment("REF-600", 30_000);
        jdbc.sql("delete from business_available_day").update();

        assertThat(formPost("/reservations/" + id + "/close", "transaction=" + payment)).isEqualTo(302);

        assertThat(jdbc.sql("select count(*) from reservation where closed_at is not null and transaction_id = ?").param(payment)
                .query(Integer.class).single()).as("closed against the payment").isEqualTo(1);
        assertThat(todaysBusinessRow()).as("the row of today, with nothing reserved any more")
                .containsEntry("available_cents", 1_234_500).containsEntry("reserved_cents", 0).containsEntry("stale", 0);
    }

    @Test
    void closingAYearlyReservationAgainstAPaymentRecordsTheNextRoundToo() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        String due = LocalDate.now(clock).plusDays(30).toString();
        formPost("/reservations", "name=Example+Telecom+bundle&scope=business&amount=300.00&reserved=100.00&yearly=on&due=" + due);
        long id = jdbc.sql("select id from reservation").query(Long.class).single();
        long payment = businessPayment("REF-600Y", 36_000);
        jdbc.sql("delete from business_available_day").update();

        assertThat(formPost("/reservations/" + id + "/close", "transaction=" + payment + "&usePaid=on")).isEqualTo(302);

        assertThat(jdbc.sql("select count(*) from reservation where closed_at is null").query(Integer.class).single()).as("next year's round is open").isEqualTo(1);
        long nextRound = jdbc.sql("select amount_cents from reservation where closed_at is null").query(Long.class).single();
        assertThat(nextRound).as("it takes the paid amount").isEqualTo(36_000);
        assertThat(storedDays()).isEqualTo(1);
        Map<String, Object> row = todaysBusinessRow();
        assertThat(((Number) row.get("available_cents")).longValue()).as("the figure of the headline now")
                .isEqualTo(1_234_500 - ((Number) row.get("reserved_cents")).longValue());
    }

    @Test
    void movingOrRemovingThePaymentOfAClosedReservationChangesNothingThatNeedsRecording() throws Exception {
        theUsualAccounts();
        fetchAfterTax();
        String due = LocalDate.now(clock).plusDays(30).toString();
        formPost("/reservations", "name=Example+Telecom+bundle&scope=business&amount=300.00&reserved=100.00&due=" + due);
        long id = jdbc.sql("select id from reservation").query(Long.class).single();
        long first = businessPayment("REF-600A", 30_000);
        long second = businessPayment("REF-600B", 30_000);
        formPost("/reservations/" + id + "/close", "transaction=" + first);
        String before = amountOf(headline(get("/"), BUSINESS));
        jdbc.sql("delete from business_available_day").update();

        assertThat(formPost("/reservations/" + id + "/link", "transaction=" + second)).isEqualTo(302);
        assertThat(formPost("/reservations/" + id + "/link", "transaction=")).isEqualTo(302);

        assertThat(amountOf(headline(get("/"), BUSINESS))).as("the number does not move, so there is nothing to record").isEqualTo(before);
        assertThat(storedDays()).isZero();
    }

    private int formPost(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
