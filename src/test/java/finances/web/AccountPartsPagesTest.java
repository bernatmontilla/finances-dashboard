package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The account page in four parts (issue #755): the overview (balance, newest transactions, the cards of its kind), the Transactions tab, Balances over time
 * and Settings of this account. Every thing the one long page could do is on one of them, the old addresses and anchors still land, and a refusal shows at the
 * top of the page that holds the form. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountPartsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-account-parts");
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
    TransactionService transactions;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransferService transfers;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElseThrow().replaceFirst("^https?://[^/]+", "");
    }

    private long createAccount(String name, String kind, String source) throws Exception {
        return createAccount(name, kind, source, "");
    }

    private long createAccount(String name, String kind, String source, String iban) throws Exception {
        HttpResponse<String> response = post("/accounts", Map.of("name", name + " " + System.nanoTime(), "scope", "private", "kind", kind, "iban", iban, "source", source));
        assertThat(response.statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("/accounts/(\\d+)$").matcher(location(response));
        assertThat(id.find()).isTrue();
        return Long.parseLong(id.group(1));
    }

    private long createAccount(String name, String kind) throws Exception {
        return createAccount(name, kind, "manual");
    }

    private static String days(int ago) {
        return LocalDate.now().minusDays(ago).toString();
    }

    /** Gives the account {@code count} booked rows, one a day, named by their number so a page can be told which rows it shows. */
    private void rows(long account, int count) {
        List<DeliveredTransaction> delivered = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            delivered.add(new DeliveredTransaction(LocalDate.now().minusDays(i + 1), null, -1234, "EUR", "Corner Grocery " + i, "NL10SHOP0000000101", "Weekly shop",
                    TransactionStatus.BOOKED, "parts-" + account + "-" + i, "raw"));
        }
        transactions.deliver(account, Source.CSV, delivered);
    }

    private static int count(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    private static String tagOf(String page, String id) {
        int at = page.indexOf("id=\"" + id + "\"");
        assertThat(at).as("an element with id " + id).isNotNegative();
        return page.substring(page.lastIndexOf('<', at), page.indexOf('>', at) + 1);
    }

    private long transfer(long account, int daysAgo, long cents, String iban) {
        long id = jdbc.sql("select coalesce(max(id), 0) + 1 from transactions").query(Long.class).single();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                        + "raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, 'booked', 'csv', ?, 1, 'raw line', '2026-01-01T10:00:00Z', "
                        + "'2026-01-01T10:00:00Z')")
                .params(id, account, days(daysAgo), cents, iban, "parts" + id).update();
        return id;
    }

    private long bookkeeping() {
        return accounts.ensureBookkeepingAccount().id();
    }

    // ----- the overview

    @Test
    void theOverviewOpensOnTheBalanceAndItsAgeThenTheNewestRowsAndHasNoChartNorHistory() throws Exception {
        long account = createAccount("Overview Current", "current");
        post("/accounts/" + account + "/balances", Map.of("amount", "100,00", "date", days(60)));
        post("/accounts/" + account + "/balances", Map.of("amount", "250,00", "date", days(3)));
        rows(account, 12);

        String page = get("/accounts/" + account).body();

        int h1 = page.indexOf("<h1");
        int tabs = page.indexOf("class=\"tabs\"");
        int balance = page.indexOf("id=\"account-balance\"");
        int add = page.indexOf("id=\"balance-new\"");
        int heading = page.indexOf("id=\"account-transactions-heading\"");
        int firstRow = page.indexOf("class=\"col-date\"");
        assertThat(List.of(h1, tabs, balance, add, heading, firstRow)).isSorted().doesNotContain(-1);
        assertThat(page.substring(balance, add)).contains("€250.00").contains("ago");
        assertThat(page).doesNotContain("<svg").doesNotContain("id=\"balance-history\"").doesNotContain("Balance history").doesNotContain("A chart needs");
        assertThat(tagOf(page, "balance-new")).startsWith("<a ").contains("/accounts/" + account + "/balances#balance-new");
        assertThat(page).contains("Add a balance").doesNotContain("Import a CSV file");
    }

    @Test
    void theOverviewShowsAtMostTenRowsWithNoSortHeadsAndNoPagerAndOffersAllTransactionsOnlyForMoreThanTen() throws Exception {
        long eleven = createAccount("Eleven Rows", "current");
        long ten = createAccount("Ten Rows", "current");
        long none = createAccount("No Rows", "current");
        rows(eleven, 11);
        rows(ten, 10);

        String page = get("/accounts/" + eleven).body();

        assertThat(count(page, "class=\"col-date\"")).as("ten rows and their head").isEqualTo(11);
        assertThat(page).contains("Corner Grocery 0").contains("Corner Grocery 9").doesNotContain("Corner Grocery 10")
                .doesNotContain("class=\"sortable\"").doesNotContain("col-date sortable").doesNotContain("class=\"pager\"")
                .contains("href=\"/accounts/" + eleven + "/transactions\"").contains("All transactions");
        assertThat(get("/accounts/" + ten).body()).doesNotContain("All transactions");
        String empty = get("/accounts/" + none).body();
        assertThat(empty).doesNotContain("All transactions").contains("No transactions yet.").contains("delivered");
    }

    // ----- the tabs

    @Test
    void eachOfTheFourPagesHasTheTabsOnceWithItsOwnMarkedAndABookkeepingAccountHasThree() throws Exception {
        long account = createAccount("Tabbed Savings", "savings");
        String[][] pages = {{"", "Overview"}, {"/transactions", "Transactions"}, {"/balances", "Balances over time"}, {"/setup", "Settings of this account"}};

        for (String[] page : pages) {
            HttpResponse<String> response = get("/accounts/" + account + page[0]);
            String body = response.body();
            assertThat(response.statusCode()).as(page[0]).isEqualTo(200);
            assertThat(count(body, "class=\"tabs\"")).as(page[0]).isEqualTo(1);
            assertThat(count(body, "<nav")).as("one nav element").isEqualTo(1);
            Matcher current = Pattern.compile("<a [^>]*aria-current=\"page\"[^>]*>([^<]*)</a>").matcher(body.substring(body.indexOf("class=\"tabs\"")));
            assertThat(current.find()).isTrue();
            assertThat(current.group(1)).isEqualTo(page[1]);
            assertThat(body.indexOf("class=\"tabs\"")).as("right after the h1").isGreaterThan(body.indexOf("<h1"));
            assertThat(body.indexOf("<nav class=\"tabs\"")).isEqualTo(-1);
            assertThat(body).contains("aria-label=\"Parts of this account\"");
        }

        long book = bookkeeping();
        String overview = get("/accounts/" + book).body();
        String tabs = overview.substring(overview.indexOf("class=\"tabs\""), overview.indexOf("</div>", overview.indexOf("class=\"tabs\"")));
        assertThat(count(tabs, "<a ")).isEqualTo(3);
        assertThat(tabs).doesNotContain("Balances over time");
        HttpResponse<String> balances = get("/accounts/" + book + "/balances");
        assertThat(balances.statusCode()).isEqualTo(302);
        assertThat(location(balances)).isEqualTo("/accounts/" + book);
        assertThat(get("/accounts/" + account + "/balances").statusCode()).isEqualTo(200);
    }

    @Test
    void anOldAddressWithAPageOrAnOrderLeadsToTheTransactionsTabAndItsLinksStayThere() throws Exception {
        long account = createAccount("Paged Current", "current");
        rows(account, 60);

        HttpResponse<String> old = get("/accounts/" + account + "?page=1&sort=amount&order=asc");
        assertThat(old.statusCode()).isEqualTo(302);
        assertThat(location(old)).isEqualTo("/accounts/" + account + "/transactions?page=1&sort=amount&order=asc");
        assertThat(location(get("/accounts/" + account + "?page=2"))).isEqualTo("/accounts/" + account + "/transactions?page=2");
        assertThat(location(get("/accounts/" + account + "?sort=date"))).isEqualTo("/accounts/" + account + "/transactions?sort=date");
        assertThat(get("/accounts/" + account).statusCode()).as("without them it is the overview").isEqualTo(200);

        String first = get("/accounts/" + account + "/transactions").body();
        assertThat(first).contains("class=\"pager\"").contains("href=\"/accounts/" + account + "/transactions?page=1\"").contains("col-date sortable")
                .contains("<h2 id=\"account-transactions-heading\"");
        assertThat(first).doesNotContain("href=\"/accounts/" + account + "?").doesNotContain("href=\"/accounts/" + account + "\\?");
        for (Matcher link = Pattern.compile("href=\"(/accounts/" + account + "[^\"]*(?:sort|page)=[^\"]*)\"").matcher(first); link.find();) {
            assertThat(link.group(1)).startsWith("/accounts/" + account + "/transactions?");
        }
        String second = get("/accounts/" + account + "/transactions?page=1&sort=amount&order=asc").body();
        assertThat(second).contains("Corner Grocery").contains("aria-sort=\"ascending\"");
    }

    // ----- the anchors of the old page

    @Test
    void theAnchorsOfTheOldPageStillExistOnTheOverviewAndLeadToTheirNewPage() throws Exception {
        long manual = createAccount("Anchor Manual", "current");
        long csv = createAccount("Anchor Csv", "current", "csv");
        long loan = createAccount("Anchor Loan", "debt");
        long saving = createAccount("Anchor Savings", "savings");
        post("/accounts/" + saving + "/archive", Map.of());

        for (long account : new long[] {manual, csv}) {
            assertThat(tagOf(get("/accounts/" + account).body(), "balance-new")).contains("href=\"/accounts/" + account + "/balances#balance-new\"");
        }
        assertThat(get("/accounts/" + saving).body()).doesNotContain("id=\"balance-new\"");
        String debt = get("/accounts/" + loan).body();
        assertThat(debt).contains("id=\"account-debt\"").contains("id=\"lender\"").contains("id=\"terms\"")
                .contains("href=\"/accounts/" + loan + "/setup#lender\"").contains("href=\"/accounts/" + loan + "/setup#terms\"");
        assertThat(debt).doesNotContain("id=\"account-bank\"");
        assertThat(get("/accounts/" + loan + "/setup").body()).contains("<section id=\"lender\"").contains("<section id=\"terms\"");
        assertThat(get("/accounts/" + loan + "/balances").body()).contains("<section id=\"balance-new\"");
    }

    // ----- Balances over time

    @Test
    void aManualAccountAddsCorrectsAndRemovesBalancesOnBalancesOverTimeAndTheHistoryIsNotFolded() throws Exception {
        long account = createAccount("Balances Savings", "savings");

        HttpResponse<String> added = post("/accounts/" + account + "/balances", Map.of("amount", "1.000,00", "date", days(60)));
        assertThat(location(added)).isEqualTo("/accounts/" + account);
        post("/accounts/" + account + "/balances", Map.of("amount", "2.500,00", "date", days(30)));
        post("/accounts/" + account + "/balances", Map.of("amount", "2.600,00", "date", days(10)));

        String page = get("/accounts/" + account + "/balances").body();
        assertThat(page).contains("<section id=\"balance-new\"").doesNotContain("<details id=\"balance-new\"").contains("<section id=\"balance-history\"")
                .contains("<svg").contains("€2,500.00").contains("€1,000.00");
        Matcher edit = Pattern.compile("/accounts/" + account + "/balances/(\\d+)/edit").matcher(page);
        assertThat(edit.find()).isTrue();
        String entry = edit.group(1);
        String form = get("/accounts/" + account + "/balances/" + entry + "/edit").body();
        assertThat(form).contains("href=\"/accounts/" + account + "/balances\"").doesNotContain("href=\"/accounts/" + account + "\"");

        HttpResponse<String> corrected = post("/accounts/" + account + "/balances/" + entry, Map.of("amount", "2.700,00", "date", days(10)));
        assertThat(location(corrected)).isEqualTo("/accounts/" + account + "/balances#balance-history");
        HttpResponse<String> removed = post("/accounts/" + account + "/balances/" + entry + "/remove", Map.of());
        assertThat(location(removed)).isEqualTo("/accounts/" + account + "/balances#balance-history");
    }

    @Test
    void aLongHistoryShowsTheNewestBalancesAndKeepsTheOlderOnesInAFold() throws Exception {
        long account = createAccount("Long History", "savings");
        for (int i = 0; i < 35; i++) {
            post("/accounts/" + account + "/balances", Map.of("amount", (100 + i) + ",00", "date", days(i + 1)));
        }

        String page = get("/accounts/" + account + "/balances").body();

        assertThat(page).contains("<details id=\"balance-history-older\"").contains("Older balances (");
        assertThat(page.indexOf("balance-history-older")).isGreaterThan(page.indexOf("id=\"balance-history\""));
        assertThat(get("/accounts/" + account).body()).doesNotContain("balance-history-older");
    }

    @Test
    void anArchivedManualAccountSaysSoAndHasNoAddFormAndACsvAccountDoesWhatAManualOneDoesPlusImport() throws Exception {
        long archived = createAccount("Archived Manual", "savings");
        post("/accounts/" + archived + "/archive", Map.of());
        String page = get("/accounts/" + archived + "/balances").body();
        assertThat(page).contains("Restore the account to enter or change balances.").doesNotContain("id=\"balance-new\"");
        assertThat(get("/accounts/" + archived).body()).doesNotContain("id=\"balance-new\"").doesNotContain("Import a CSV file");

        long csv = createAccount("Csv Account", "current", "csv");
        String overview = get("/accounts/" + csv).body();
        assertThat(overview).contains("Import a CSV file").contains("/accounts/" + csv + "/import").contains("id=\"balance-new\"");
        assertThat(post("/accounts/" + csv + "/balances", Map.of("amount", "10,00", "date", days(1))).statusCode()).isEqualTo(302);
        assertThat(get("/accounts/" + csv + "/balances").body()).contains("<section id=\"balance-new\"").contains("€10.00");
    }

    @Test
    void anInvestmentHoldsItsFlowsOnBalancesOverTimeAndItsFiguresAndProposalsOnTheOverview() throws Exception {
        long fund = createAccount("Parts Fund", "investment");
        post("/accounts/" + fund + "/balances", Map.of("amount", "1.050,00", "date", days(60)));
        post("/accounts/" + fund + "/balances", Map.of("amount", "1.100,00", "date", days(30)));
        assertThat(location(post("/accounts/" + fund + "/flows", Map.of("amount", "1.000,00", "direction", "deposit", "date", days(40)))))
                .isEqualTo("/accounts/" + fund + "/balances#account-flows");

        String overview = get("/accounts/" + fund).body();
        assertThat(overview).contains("id=\"account-investment\"").contains("Put in: €1,000.00").contains("Gain or loss at " + DateText.longDate(LocalDate.now().minusDays(30)) + ": €100.00").contains("Simple return: 10.0%")
                .doesNotContain("id=\"account-flows\"").doesNotContain("name=\"direction\"").contains("/accounts/" + fund + "/balances#account-flows");
        String balances = get("/accounts/" + fund + "/balances").body();
        assertThat(balances).contains("<section id=\"account-flows\"").contains("name=\"direction\"").contains("/accounts/" + fund + "/flows/");
        assertThat(balances).contains("<svg");
        Matcher edit = Pattern.compile("/accounts/" + fund + "/flows/(\\d+)/edit").matcher(balances);
        assertThat(edit.find()).isTrue();
        String flow = edit.group(1);
        assertThat(get("/accounts/" + fund + "/flows/" + flow + "/edit").body()).contains("href=\"/accounts/" + fund + "/balances\"");
        assertThat(location(post("/accounts/" + fund + "/flows/" + flow, Map.of("amount", "900,00", "direction", "deposit", "date", days(40)))))
                .isEqualTo("/accounts/" + fund + "/balances#account-flows");
        assertThat(location(post("/accounts/" + fund + "/flows/" + flow + "/remove", Map.of()))).isEqualTo("/accounts/" + fund + "/balances#account-flows");
    }

    // ----- Settings of this account

    @Test
    void settingsOfThisAccountHoldEditArchiveAndRestoreAndABookkeepingAccountOnlyRename() throws Exception {
        long account = createAccount("Setup Current", "current");

        String setup = get("/accounts/" + account + "/setup").body();
        assertThat(setup).contains("/accounts/" + account + "/edit").contains("/accounts/" + account + "/archive").doesNotContain("/rename");
        assertThat(get("/accounts/" + account).body()).doesNotContain("/accounts/" + account + "/edit").doesNotContain("/accounts/" + account + "/archive");
        assertThat(location(post("/accounts/" + account + "/archive", Map.of()))).isEqualTo("/accounts");
        assertThat(get("/accounts/" + account + "/setup").body()).contains("/accounts/" + account + "/restore").doesNotContain("/accounts/" + account + "/archive");
        assertThat(location(post("/accounts/" + account + "/restore", Map.of()))).isEqualTo("/accounts/" + account);
        assertThat(get("/accounts/" + account + "/edit").statusCode()).isEqualTo(200);

        long book = bookkeeping();
        String bookSetup = get("/accounts/" + book + "/setup").body();
        assertThat(bookSetup).contains("/accounts/" + book + "/rename").doesNotContain("/edit\"").doesNotContain("/archive").doesNotContain("/restore");
        String overview = get("/accounts/" + book).body();
        assertThat(overview).contains("read-only").doesNotContain("id=\"account-balance\"");
    }

    @Test
    void aRefusedArchiveShowsItsBoxAtTheTopOfSettingsOfThisAccount() throws Exception {
        long book = bookkeeping();

        HttpResponse<String> refused = post("/accounts/" + book + "/archive", Map.of());

        assertThat(refused.statusCode()).isEqualTo(400);
        String body = refused.body();
        assertThat(body).contains("id=\"account-refusal\"").contains("<h1");
        assertThat(body.indexOf("id=\"account-refusal\"")).isGreaterThan(body.indexOf("class=\"tabs\""));
        assertThat(body).contains("aria-current=\"page\"").contains("Settings of this account");
        assertThat(body.substring(body.indexOf("aria-current=\"page\""), body.indexOf("aria-current=\"page\"") + 80)).contains("Settings of this account");
    }

    // ----- the debt account

    private long loan() throws Exception {
        long loan = createAccount("Parts Loan", "debt");
        post("/accounts/" + loan + "/balances", Map.of("amount", "1.000,00", "date", days(10)));
        return loan;
    }

    @Test
    void aDebtHoldsItsKindTermsAndFixedCostOnTheOverviewAndItsLenderTermsAndKindOnSettings() throws Exception {
        long loan = loan();
        assertThat(location(post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(5), "rate", "6", "payment", "100,00"))))
                .isEqualTo("/accounts/" + loan + "/setup#terms");

        String overview = get("/accounts/" + loan).body();
        assertThat(overview).contains("id=\"account-debt\"").contains("General loan").contains("id=\"debt-fixed-cost-offer\"")
                .contains("No lender entered.").doesNotContain("name=\"rate\"").doesNotContain("id=\"termsRate\"").doesNotContain("id=\"debtKind\"");
        String setup = get("/accounts/" + loan + "/setup").body();
        assertThat(setup).contains("id=\"lenderName\"").contains("id=\"termsRate\"").contains("id=\"debtKind\"").contains("/accounts/" + loan + "/terms/")
                .contains("/edit\"");
        assertThat(location(post("/accounts/" + loan + "/lender", Map.of("name", "Example Landlord", "iban", "")))).isEqualTo("/accounts/" + loan + "/setup#lender");
        assertThat(get("/accounts/" + loan).body()).contains("Lender: Example Landlord");
        assertThat(location(post("/accounts/" + loan + "/debt-kind", Map.of("kind", "student")))).isEqualTo("/accounts/" + loan + "/setup#terms");

        Matcher edit = Pattern.compile("/accounts/" + loan + "/terms/(\\d+)/edit").matcher(setup);
        assertThat(edit.find()).isTrue();
        String terms = edit.group(1);
        assertThat(get("/accounts/" + loan + "/terms/" + terms + "/edit").body()).contains("href=\"/accounts/" + loan + "/setup#terms\"");
        assertThat(location(post("/accounts/" + loan + "/terms/" + terms, Map.of("from", days(5), "rate", "5", "payment", "90,00"))))
                .isEqualTo("/accounts/" + loan + "/setup#terms");
        assertThat(location(post("/accounts/" + loan + "/terms/" + terms + "/remove", Map.of()))).isEqualTo("/accounts/" + loan + "/setup#terms");
    }

    // ----- where a refusal shows

    private void assertRefusedAtTop(HttpResponse<String> refused, String expectedTab, String formId) {
        assertThat(refused.statusCode()).isEqualTo(400);
        String body = refused.body();
        int box = body.indexOf("id=\"account-refusal\"");
        assertThat(box).as("the box is on the page").isPositive();
        assertThat(box).as("under the tabs and above the page's content").isGreaterThan(body.indexOf("class=\"tabs\""));
        int content = Math.min(body.indexOf("id=\"" + formId + "\""), body.indexOf("id=\"account-balance\"") < 0 ? Integer.MAX_VALUE : body.indexOf("id=\"account-balance\""));
        assertThat(box).as("above " + formId).isLessThan(content);
        Matcher current = Pattern.compile("aria-current=\"page\"[^>]*>([^<]*)</a>").matcher(body);
        assertThat(current.find()).isTrue();
        assertThat(current.group(1)).isEqualTo(expectedTab);
    }

    @Test
    void aRefusedBalanceFlowLenderTermsOrKindShowsOnThePageThatHoldsItsFormWithTheBoxAtTheTop() throws Exception {
        long saving = createAccount("Refusal Savings", "savings");
        long fund = createAccount("Refusal Fund", "investment");
        long loan = loan();

        HttpResponse<String> balance = post("/accounts/" + saving + "/balances", Map.of("amount", "abc", "date", days(0)));
        assertRefusedAtTop(balance, "Balances over time", "balance-new");
        assertThat(balance.body()).contains("href=\"#amount\"").contains("role=\"alert\"");
        HttpResponse<String> flow = post("/accounts/" + fund + "/flows", Map.of("amount", "0", "direction", "deposit", "date", days(1)));
        assertRefusedAtTop(flow, "Balances over time", "account-flows");
        assertThat(flow.body()).contains("href=\"#flowAmount\"");
        HttpResponse<String> terms = post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(5), "rate", "6", "payment", "abc"));
        assertRefusedAtTop(terms, "Settings of this account", "terms");
        assertThat(terms.body()).contains("<section id=\"terms\"");
        HttpResponse<String> lender = post("/accounts/" + loan + "/lender", Map.of("name", "Example Landlord", "iban", "not an iban"));
        assertThat(lender.statusCode()).isEqualTo(400);
        assertThat(lender.body()).contains("id=\"account-refusal\"").contains("href=\"#lenderIban\"").contains("<section id=\"lender\"");
        assertRefusedAtTop(post("/accounts/" + loan + "/lender", Map.of("name", "Example Landlord", "iban", "not an iban")), "Settings of this account", "lender");
        post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(5), "rate", "6", "payment", "100,00"));
        HttpResponse<String> kind = post("/accounts/" + loan + "/debt-kind", Map.of("kind", "nonsense"));
        assertThat(kind.statusCode()).isEqualTo(400);
        assertThat(kind.body()).contains("id=\"account-refusal\"").contains("<section id=\"terms\"");
    }

    @Test
    void aRefusedFlowProposalAnswerAndADebtLinkActionShowOnTheOverviewWithTheBoxAtTheTop() throws Exception {
        long loan = loan();

        long current = createAccount("Answer Current", "current", "manual", "NL51XMPL0000000931");
        long fundWithIban = createAccount("Answer Fund Iban", "investment", "manual", "NL24XMPL0000000932");
        long proposed = transfer(current, 10, -12_300, "NL24XMPL0000000932");
        transfers.recognise();
        assertThat(post("/accounts/" + fundWithIban + "/flow-proposals/" + proposed + "/confirm", Map.of()).statusCode()).isEqualTo(302);
        HttpResponse<String> answer = post("/accounts/" + fundWithIban + "/flow-proposals/" + proposed + "/confirm", Map.of());
        assertThat(answer.statusCode()).isEqualTo(400);
        assertThat(answer.body()).contains("id=\"account-refusal\"").contains("id=\"account-investment\"").contains("id=\"account-balance\"");
        assertThat(answer.body().indexOf("id=\"account-refusal\"")).isLessThan(answer.body().indexOf("id=\"account-balance\""));
        assertRefusedAtTop(answer, "Overview", "account-investment");
        assertThat(answer.body()).contains("class=\"tabs\"");

        long unrelated = transfer(current, 4, -1_234, "NL10SHOP0000000101"); // a row nobody proposed for this loan
        HttpResponse<String> link = post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(unrelated)));
        assertThat(link.statusCode()).isEqualTo(400);
        assertThat(link.body()).contains("id=\"account-refusal\"").contains("id=\"account-debt\"");
        assertRefusedAtTop(link, "Overview", "account-debt");
    }

    @Test
    void aFlowProposalAnswerLeadsBackToTheInvestmentCardAndTheUndoOfARejectionToo() throws Exception {
        long current = createAccount("Proposal Current", "current", "manual", "NL51XMPL0000000911");
        long fund = createAccount("Proposal Fund", "investment", "manual", "NL24XMPL0000000912");
        long toConfirm = transfer(current, 10, -12_300, "NL24XMPL0000000912");
        long toReject = transfer(current, 20, 4_000, "NL24XMPL0000000912");
        transfers.recognise();

        String overview = get("/accounts/" + fund).body();
        assertThat(overview).contains("id=\"flow-proposals\"").contains("Proposed from transfers").doesNotContain("id=\"flow-rejections\"");
        assertThat(location(post("/accounts/" + fund + "/flow-proposals/" + toConfirm + "/confirm", Map.of()))).isEqualTo("/accounts/" + fund + "#account-investment");
        assertThat(location(post("/accounts/" + fund + "/flow-proposals/" + toReject + "/reject", Map.of()))).isEqualTo("/accounts/" + fund + "#account-investment");

        String balances = get("/accounts/" + fund + "/balances").body();
        assertThat(balances).contains("id=\"flow-rejections\"").contains("/flow-proposals/" + toReject + "/undo").contains("/flows/");
        assertThat(get("/accounts/" + fund).body()).doesNotContain("id=\"flow-rejections\"").doesNotContain("/undo");
        assertThat(location(post("/accounts/" + fund + "/flow-proposals/" + toReject + "/undo", Map.of()))).isEqualTo("/accounts/" + fund + "#account-investment");
    }

    @Test
    void aDebtLinkActionLeadsBackToTheDebtCard() throws Exception {
        long loan = createAccount("Linked Loan", "debt", "manual", "NL67XMPL0000000922");
        post("/accounts/" + loan + "/balances", Map.of("amount", "10.000,00", "date", days(10)));
        post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(400), "rate", "6", "payment", "200,00"));
        long payer = createAccount("Debt Payer", "current", "manual", "NL51XMPL0000000921");
        long payment = transfer(payer, 5, -20_000, "NL67XMPL0000000922");

        assertThat(location(post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(payment))))).isEqualTo("/accounts/" + loan + "#account-debt");
        assertThat(get("/accounts/" + loan).body()).contains("id=\"debt-links\"").contains("/debt-links/" + payment + "/remove");
        assertThat(location(post("/accounts/" + loan + "/debt-links/" + payment + "/remove", Map.of()))).isEqualTo("/accounts/" + loan + "#account-debt");
    }

    // ----- the savings and bank accounts

    @Test
    void aSavingsAccountKeepsItsGoalsAndTheLinkToAddOneOnTheOverview() throws Exception {
        long saving = createAccount("Goals Savings", "savings");

        String page = get("/accounts/" + saving).body();
        assertThat(page).contains("id=\"account-goals\"").contains("href=\"/goals?account=" + saving + "\"");
        post("/accounts/" + saving + "/archive", Map.of());
        assertThat(get("/accounts/" + saving).body()).contains("id=\"account-goals\"").doesNotContain("href=\"/goals?account=");
        assertThat(get("/accounts/" + saving + "/balances").body()).doesNotContain("id=\"account-goals\"");
    }

    @Test
    void aBankAccountHasNoAddBalanceLinkAndSaysItsBalancesAreNotEnteredByHand() throws Exception {
        long bankAccount = accounts.addFromBank("Parts Bank Account", Scope.PRIVATE, Kind.CURRENT, null).id();

        String page = get("/accounts/" + bankAccount).body();

        assertThat(page).doesNotContain("id=\"balance-new\"").doesNotContain("Import a CSV file");
        assertThat(get("/accounts/" + bankAccount + "/balances").body()).contains("Balances of this account are not entered by hand.")
                .doesNotContain("id=\"balance-new\"");
    }
}
