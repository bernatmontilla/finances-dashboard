package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.AsOfBasis;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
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
 * The age of every figure and the marks on stale ones, through the real application on a temporary data folder (issue #11).
 * The accounts and the bank facts (consents, runs) are put straight into the database, relative to now, so each source
 * and each reason is on the page at once. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StalePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-stale");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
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

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"sync_run", "bank_account", "bank_consent", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        now = Instant.now(clock);
    }

    private String get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    // ----- the facts, put in relative to now

    /** An authorised consent that is valid for the given number of days more; its session file is there. */
    private long consent(String bank, String status, long validForDays) throws IOException {
        jdbc.sql("""
                insert into bank_consent (bank_name, bank_country, psu_type, required_psu_headers, created_at, valid_until, status, status_changed_at)
                values (?, 'NL', 'personal', '', ?, ?, ?, ?)
                """)
                .params(bank, now.minus(30, ChronoUnit.DAYS).toString(), now.plus(validForDays, ChronoUnit.DAYS).toString(), status, now.toString())
                .update();
        long id = jdbc.sql("select max(id) from bank_consent").query(Long.class).single();
        Path secrets = Files.createDirectories(DATA.resolve("secrets"));
        Files.writeString(secrets.resolve("enable-banking-session-" + id), "fictional-session");
        return id;
    }

    private long bankAccount(String name, long consent, int index) {
        var account = accounts.addFromBank(name, Scope.PRIVATE, Kind.CURRENT, null);
        jdbc.sql("""
                insert into bank_account (consent_id, uid, iban, currency, account_id, linked_at)
                values (?, ?, ?, 'EUR', ?, ?)
                """).params(consent, "uid-" + index, "NL51XMPL000000000" + index, account.id(), now.toString()).update();
        return account.id();
    }

    private void run(long account, Instant started, boolean ok, String reason) {
        jdbc.sql("""
                insert into sync_run (account_id, started_at, finished_at, trigger, headers_sent, outcome, reason)
                values (?, ?, ?, 'scheduled', 0, ?, ?)
                """).params(account, started.toString(), started.toString(), ok ? "ok" : "failed", reason).update();
    }

    private void bankBalance(long account, Instant asOf) {
        LocalDate day = LocalDate.ofInstant(asOf, clock.getZone());
        accounts.addBankBalance(account, Money.eur(123456), day, "CLBD", asOf, AsOfBasis.BANK_TIME);
    }

    private long manual(String name, Kind kind, Integer balanceDaysOld) {
        long id = accounts.addManual(name, Scope.PRIVATE, kind, null).id();
        if (balanceDaysOld != null) {
            accounts.addBalance(id, Money.eur(25000), LocalDate.now(clock).minusDays(balanceDaysOld));
        }
        return id;
    }

    /** The list item of the account with this name in the list of accounts (the last one: the line at the top also links to it). */
    private static String row(String page, String name) {
        Matcher item = Pattern.compile("<li>(?:(?!</li>).)*?>" + Pattern.quote(name) + "</a>.*?</li>", Pattern.DOTALL).matcher(page);
        String last = null;
        while (item.find()) {
            last = item.group();
        }
        assertThat(last).as("a row for " + name).isNotNull();
        return last;
    }

    private void aFreshAFailedAnExpiredAndAnOldAccount() throws IOException {
        long bankA = consent("Example Bank", "authorized", 90);
        long bankB = consent("Sample Savings Bank", "expired", 90);

        long fresh = bankAccount("Fresh Bank Account", bankA, 1);
        bankBalance(fresh, now.minus(2, ChronoUnit.HOURS));
        run(fresh, now.minus(2, ChronoUnit.HOURS), true, null);

        long failed = bankAccount("Failed Bank Account", bankA, 2);
        bankBalance(failed, now.minus(26, ChronoUnit.HOURS));
        run(failed, now.minus(26, ChronoUnit.HOURS), true, null);
        run(failed, now.minus(2, ChronoUnit.HOURS), false, "rate_limited");

        long expired = bankAccount("Expired Bank Account", bankB, 3);
        bankBalance(expired, now.minus(3, ChronoUnit.DAYS));
        run(expired, now.minus(3, ChronoUnit.DAYS), true, null);
        run(expired, now.minus(1, ChronoUnit.DAYS), false, "consent_expired");

        manual("Old Manual Account", Kind.CURRENT, 20);
        manual("Recent Manual Account", Kind.CURRENT, 0);
        manual("Empty Manual Account", Kind.SAVINGS, null);
    }

    // ----- the overview

    @Test
    void theOverviewMarksEachStaleFigureWithItsReasonAndLeavesTheOthersAlone() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        String page = get("/");

        String fresh = row(page, "Fresh Bank Account");
        assertThat(fresh).contains("€1,234.56").containsPattern("\\((today|yesterday) \\d\\d:\\d\\d\\)").doesNotContain(StaleSign.SIGN);
        String failed = row(page, "Failed Bank Account");
        assertThat(failed).contains(StaleSign.SIGN).contains("sync failed: the bank limits fetches, wait about six hours");
        String expired = row(page, "Expired Bank Account");
        assertThat(expired).contains(StaleSign.SIGN).contains("consent expired");
        String old = row(page, "Old Manual Account");
        assertThat(old).contains(StaleSign.SIGN).contains("not updated for 20 days").contains("(20 days ago)");
        // A stale figure keeps its age, as a badge, beside the red word (hard rule 9, issue #304).
        assertThat(old).contains("<summary>2 weeks ago<span class=\"visually-hidden\">: Old Manual Account</span></summary>")
                .contains("<summary>" + StaleSign.SIGN + ": Old Manual Account</span></summary>");
        assertThat(row(page, "Recent Manual Account")).doesNotContain(StaleSign.SIGN).contains("(today)").contains("<summary>today<span class=\"visually-hidden\">: Recent Manual Account</span></summary>");
        assertThat(row(page, "Empty Manual Account")).contains("No balance yet").doesNotContain(StaleSign.SIGN);
    }

    @Test
    void theMarkDoesNotRelyOnColourAlone() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        String old = row(get("/"), "Old Manual Account");

        // A word and a sign inside a control that opens on tap or from the keyboard, with no script involved.
        assertThat(old).contains("<details class=\"stale\"").contains("<summary>" + StaleSign.SIGN + ": Old Manual Account</span></summary>")
                .contains("title=\"not updated for 20 days\"");
    }

    @Test
    void oneLineAtTheTopNamesTheAccountsThatNeedAttentionAndLinksToThem() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        String page = get("/");

        Matcher line = Pattern.compile("<li id=\"attention\".*?cause-action", Pattern.DOTALL).matcher(page);
        assertThat(line.find()).isTrue();
        assertThat(line.group()).contains("2 accounts have a figure that may be out of date")
                .contains(">Failed Bank Account</a>").contains(">Old Manual Account</a>").contains("not updated for")
                .as("its cause is the ended consent, said once and with its own fix (issue #846)").doesNotContain("Expired Bank Account")
                .doesNotContain("Fresh Bank Account").doesNotContain("Recent Manual Account").doesNotContain("Empty Manual Account");
        assertThat(line.start()).as("it is above the accounts").isLessThan(page.indexOf("Fresh Bank Account"));
    }

    @Test
    void nothingIsAnnouncedWhenEverythingIsFresh() throws Exception {
        long consent = consent("Example Bank", "authorized", 90);
        long fresh = bankAccount("Fresh Bank Account", consent, 1);
        bankBalance(fresh, now.minus(1, ChronoUnit.HOURS));
        run(fresh, now.minus(1, ChronoUnit.HOURS), true, null);
        manual("Recent Manual Account", Kind.CURRENT, 3);

        String page = get("/");

        assertThat(page).doesNotContain("id=\"attention\"").doesNotContain(StaleSign.SIGN).doesNotContain("ends on");
    }

    @Test
    void anArchivedAccountIsNotCountedInTheLineAtTheTop() throws Exception {
        long old = manual("Old Manual Account", Kind.CURRENT, 20);
        manual("Another Old Account", Kind.CURRENT, 30);
        assertThat(get("/")).contains("2 accounts have a figure that may be out of date");

        accounts.archive(old);

        String page = get("/");
        assertThat(page).contains("1 account has a figure that may be out of date").doesNotContain("Old Manual Account");
    }

    @Test
    void aConsentThatEndsWithinFourteenDaysIsAnnouncedWithRenewBeforeAnythingIsStale() throws Exception {
        long soon = consent("Example Bank", "authorized", 10);
        long account = bankAccount("Fresh Bank Account", soon, 1);
        bankBalance(account, now.minus(1, ChronoUnit.HOURS));
        run(account, now.minus(1, ChronoUnit.HOURS), true, null);
        long later = consent("Sample Savings Bank", "authorized", 40);
        long other = bankAccount("Other Bank Account", later, 2);
        bankBalance(other, now.minus(1, ChronoUnit.HOURS));
        run(other, now.minus(1, ChronoUnit.HOURS), true, null);

        String page = get("/");

        String endsOn = DateText.longDate(now.plus(10, ChronoUnit.DAYS).atZone(clock.getZone()).toLocalDate());
        assertThat(page).contains("The consent for Example Bank ends on " + endsOn).contains("in 10 days")
                .contains("/settings/bank/consents/" + soon + "/renew").doesNotContain("Sample Savings Bank ends")
                .doesNotContain("/settings/bank/consents/" + later + "/renew").doesNotContain("id=\"attention\"");
    }

    /** Issue #846: ended consents are causes in the banner, so they no longer push a consent that ends soon out of the cards; each has its own Renew. */
    @Test
    void aConsentThatEndsSoonIsACardWithRenewHoweverManyHaveEnded() throws Exception {
        long endedOne = consent("Example Bank", "expired", 90);
        bankAccount("Expired Bank Account", endedOne, 1);
        long endedTwo = consent("Sample Savings Bank", "expired", 90);
        bankAccount("Second Expired Account", endedTwo, 2);
        long soon = consent("Example Bank Business", "authorized", 10);
        long fresh = bankAccount("Fresh Bank Account", soon, 3);
        bankBalance(fresh, now.minus(1, ChronoUnit.HOURS));
        run(fresh, now.minus(1, ChronoUnit.HOURS), true, null);

        String page = get("/");

        String needs = page.substring(page.indexOf("id=\"needs-you\""), page.indexOf("class=\"headline-side\""));
        assertThat(needs).contains("1 thing needs you").doesNotContain("has expired").contains("id=\"consent-ends-" + soon + "\"")
                .contains("The consent for Example Bank Business ends").contains("in 10 days").contains("/settings/bank/consents/" + soon + "/renew");
        String causes = page.substring(page.indexOf("id=\"out-of-date\""), page.indexOf("id=\"needs-you\""));
        assertThat(causes).contains("/settings/bank/consents/" + endedOne + "/renew").contains("/settings/bank/consents/" + endedTwo + "/renew")
                .doesNotContain("/settings/bank/consents/" + soon + "/renew");
    }

    @Test
    void aConsentThatEndsWithinFourteenDaysButHasOnlyArchivedAccountsIsNotAnnounced() throws Exception {
        long soon = consent("Example Bank", "authorized", 5);
        long account = bankAccount("Fresh Bank Account", soon, 1);
        accounts.archive(account);

        assertThat(get("/")).doesNotContain("ends on");
    }

    /** Issue #657: an ended consent is a cause in the banner of Today with Renew, and names the accounts it leaves out of date (issue #846). */
    @Test
    void aConsentThatHasEndedIsACauseWithRenewAndNamesItsAccounts() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();
        long ended = jdbc.sql("select id from bank_consent where bank_name = 'Sample Savings Bank'").query(Long.class).single();
        long live = jdbc.sql("select id from bank_consent where bank_name = 'Example Bank'").query(Long.class).single();

        String page = get("/");

        String causes = page.substring(page.indexOf("id=\"out-of-date\""), page.indexOf("</section>", page.indexOf("id=\"out-of-date\"")));
        assertThat(causes).containsOnlyOnce("The consent for Sample Savings Bank has expired").contains("/settings/bank/consents/" + ended + "/renew")
                .containsOnlyOnce(">Expired Bank Account</a>").doesNotContain("/settings/bank/consents/" + live + "/renew");
        assertThat(page).as("with nothing else waiting, the page does not say that nothing needs you").doesNotContain("Nothing needs you");
    }

    /**
     * Issue #851: a consent the bank ended before its end date must not say "was valid until" a date still to come. An end date of today or earlier
     * keeps the old line; the consent page and the account page say the same.
     */
    @Test
    void anEndedConsentSaysItEndedEarlyOnlyWhenItsEndDateIsStillToCome() throws Exception {
        long early = consent("Example Bank", "expired", 90);
        long earlyAccount = bankAccount("Everyday", early, 1);
        long today = consent("Sample Savings Bank", "expired", 0);
        long todayAccount = bankAccount("Savings", today, 2);
        long past = consent("Example Bank Business", "expired", -5);
        long pastAccount = bankAccount("Business", past, 3);
        String endsEarly = "It ended before its end date of " + DateText.longDate(LocalDate.ofInstant(now.plus(90, ChronoUnit.DAYS), clock.getZone()));

        assertThat(get("/settings/bank/consents/" + early)).contains(endsEarly).doesNotContain("It was valid until")
                .as("the longer line wraps at 360 px").doesNotContain("nowrap muted\">It ended");
        assertThat(get("/accounts/" + earlyAccount)).contains(endsEarly).doesNotContain("It was valid until");
        for (long[] ended : new long[][] {{today, todayAccount}, {past, pastAccount}}) {
            assertThat(get("/settings/bank/consents/" + ended[0])).contains("It was valid until").doesNotContain("It ended before its end date");
            assertThat(get("/accounts/" + ended[1])).contains("It was valid until").doesNotContain("It ended before its end date");
        }
    }

    @Test
    void aConsentThatHasEndedButHasOnlyArchivedAccountsIsNotInNeedsYou() throws Exception {
        long ended = consent("Sample Savings Bank", "expired", 90);
        accounts.archive(bankAccount("Expired Bank Account", ended, 3));

        assertThat(get("/")).doesNotContain("has expired");
    }

    // ----- the transactions list (issue #768)

    private static String listLine(String page) {
        Matcher line = Pattern.compile("<div class=\"list-line muted\">.*?</div>", Pattern.DOTALL).matcher(page);
        assertThat(line.find()).as("the age line of the list").isTrue();
        return line.group();
    }

    private long idOf(String name) {
        return jdbc.sql("select id from account where name = ?").param(name).query(Long.class).single();
    }

    @Test
    void theTransactionsListMarksItsAgeWhenTheLinkOfAnAccountItCoversFailedOrExpired() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        assertThat(listLine(get("/transactions?account=" + idOf("Expired Bank Account")))).contains(StaleSign.SIGN).contains("consent expired");
        assertThat(listLine(get("/transactions?account=" + idOf("Failed Bank Account")))).contains(StaleSign.SIGN)
                .contains("sync failed: the bank limits fetches");
        assertThat(listLine(get("/transactions?account=" + idOf("Fresh Bank Account")))).doesNotContain(StaleSign.SIGN);
        // No filter: every active account is covered, and some are stale. The mark shows even though nothing was delivered.
        String all = listLine(get("/transactions"));
        assertThat(all).contains(StaleSign.SIGN).contains("<details class=\"stale\"");
    }

    @Test
    void theTransactionsListHasNoMarkWhenEveryAccountItCoversIsFresh() throws Exception {
        long consent = consent("Example Bank", "authorized", 90);
        long fresh = bankAccount("Fresh Bank Account", consent, 1);
        bankBalance(fresh, now.minus(1, ChronoUnit.HOURS));
        run(fresh, now.minus(1, ChronoUnit.HOURS), true, null);

        assertThat(listLine(get("/transactions"))).doesNotContain(StaleSign.SIGN);
    }

    @Test
    void anInvalidFilterShowsNoListLineAndNoMark() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        assertThat(get("/transactions?from=not-a-date")).doesNotContain("list-line muted").doesNotContain(StaleSign.SIGN);
    }

    // ----- the accounts page and the account page

    @Test
    void theAccountsPageAndTheAccountPageMarkTheSameWay() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();

        String list = get("/accounts");
        assertThat(row(list, "Failed Bank Account")).contains(StaleSign.SIGN).contains("sync failed");
        assertThat(row(list, "Fresh Bank Account")).doesNotContain(StaleSign.SIGN);
        assertThat(row(list, "Old Manual Account")).contains("not updated for 20 days");

        long oldId = jdbc.sql("select id from account where name = 'Old Manual Account'").query(Long.class).single();
        long freshId = jdbc.sql("select id from account where name = 'Fresh Bank Account'").query(Long.class).single();
        long expiredId = jdbc.sql("select id from account where name = 'Expired Bank Account'").query(Long.class).single();
        assertThat(get("/accounts/" + oldId)).contains(StaleSign.SIGN).contains("not updated for 20 days");
        assertThat(get("/accounts/" + expiredId)).contains(StaleSign.SIGN).contains("consent expired");
        assertThat(get("/accounts/" + freshId)).doesNotContain(StaleSign.SIGN);
    }

    /** Issue #726: an out-of-date balance on the accounts list leads to where it is brought up to date; a fresh one and an archived one lead nowhere. */
    @Test
    void anOutOfDateBalanceOnTheAccountsListLinksToWhereItIsUpdatedAndAFreshOrArchivedOneDoesNot() throws Exception {
        aFreshAFailedAnExpiredAndAnOldAccount();
        long csv = accounts.addCsv("Old Csv Account", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(csv, Money.eur(25000), LocalDate.now(clock).minusDays(20));
        long archived = manual("Old Archived Account", Kind.CURRENT, 20);
        accounts.archive(archived);
        long oldId = jdbc.sql("select id from account where name = 'Old Manual Account'").query(Long.class).single();
        long failedId = jdbc.sql("select id from account where name = 'Failed Bank Account'").query(Long.class).single();

        String list = get("/accounts");

        assertThat(row(list, "Old Manual Account")).contains("href=\"/accounts/" + oldId + "#balance-new\"").contains(">Add a balance<");
        assertThat(row(list, "Old Csv Account")).contains("href=\"/accounts/" + csv + "/import\"").contains(">Import a file<");
        assertThat(row(list, "Failed Bank Account")).contains("href=\"/accounts/" + failedId + "#account-bank\"").contains(">See the bank link<");
        assertThat(row(list, "Fresh Bank Account")).doesNotContain("update-link");
        assertThat(row(list, "Recent Manual Account")).doesNotContain("update-link");
        assertThat(row(list, "Old Archived Account")).doesNotContain("update-link").doesNotContain("Add a balance");
        assertThat(list.split("href=\"/accounts/new\"", -1).length - 1).as("the add button once").isEqualTo(1);
    }

    @Test
    void anOldBalanceInTheHistoryOfAnAccountIsNotMarkedOnlyTheCurrentOne() throws Exception {
        long id = manual("Recent Manual Account", Kind.CURRENT, 40);
        accounts.addBalance(id, Money.eur(300), LocalDate.now(clock).minusDays(2));

        assertThat(get("/accounts/" + id)).doesNotContain(StaleSign.SIGN);
    }

    @Test
    void theAccountPageOfABankAccountWithoutAnyBalanceStillShowsTheMark() throws Exception {
        long bankB = consent("Sample Savings Bank", "expired", 90);
        long id = bankAccount("Brand New Bank Account", bankB, 4);

        assertThat(get("/accounts/" + id)).contains(StaleSign.SIGN).contains("consent expired");
    }

    @Test
    void aStaleBankFigureWithoutAnyBalanceStillSaysWhy() throws Exception {
        long bankB = consent("Sample Savings Bank", "expired", 90);
        bankAccount("Brand New Bank Account", bankB, 4);

        String page = get("/");

        assertThat(row(page, "Brand New Bank Account")).contains("No balance yet").contains("consent expired");
    }

    @Test
    void theLimitsAreReadFromConfigurationWithTheDocumentedNames() throws IOException {
        String readme = Files.readString(Path.of("README.md"));
        for (String name : new String[] {"finances.freshness.bank-sync-hours", "finances.freshness.current-days",
                "finances.freshness.savings-days", "finances.freshness.investment-days", "finances.freshness.debt-days"}) {
            assertThat(readme).as("documented in README.md").contains(name);
        }
    }
}
