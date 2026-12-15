package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountException;
import finances.money.AmountFormatException;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The accounts pages through the real application on a temporary data folder: the owner's
 * journey from "no accounts" to an overview with balances. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-accounts");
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

    @org.springframework.beans.factory.annotation.Autowired
    finances.accounts.TransactionService transactions;

    @org.springframework.beans.factory.annotation.Autowired
    finances.categories.CategoryService categories;

    @org.springframework.beans.factory.annotation.Autowired
    finances.accounts.TransferService transfers;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form, String... headers) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Posts and follows the redirect the way a browser does; returns the account id from {@code /accounts/{id}}. */
    private long createAccount(String name, String scope, String kind, String iban) throws Exception {
        HttpResponse<String> response = post("/accounts", Map.of("name", name, "scope", scope, "kind", kind, "iban", iban));
        assertThat(response.statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("/accounts/(\\d+)$").matcher(response.headers().firstValue("Location").orElseThrow());
        assertThat(id.find()).isTrue();
        return Long.parseLong(id.group(1));
    }

    /** The date as the age line shows it: "5 January 2027". */
    private static String longDays(int ago) {
        return DateText.longDate(LocalDate.now().minusDays(ago));
    }

    private static String days(int ago) {
        return LocalDate.now().minusDays(ago).toString();
    }

    @Test
    void anAccountPageDrawsTheBalanceOverTimeAsAnInlineChartWithItsFiguresAsText() throws Exception {
        long saving = createAccount("Chart Savings", "private", "savings", "");
        post("/accounts/" + saving + "/balances", Map.of("amount", "1.000,00", "date", days(60)));
        post("/accounts/" + saving + "/balances", Map.of("amount", "2.500,00", "date", days(30)));

        String page = balancesOf(saving);

        assertThat(page).contains("<svg").contains("viewBox=\"0 0 ").contains("aria-hidden=\"true\"").contains("vector-effect=\"non-scaling-stroke\"");
        assertThat(page).contains("From " + longDays(60) + " to " + longDays(0) + ": lowest €1,000.00, highest €2,500.00.");
        // Past the limit of a savings account (45 days) the last balance stops being carried: the picture says it is not known.
        assertThat(page).contains("not zero").doesNotContain("style=\"");
        assertThat(page).doesNotContain("A chart needs balances");
        // The same values as a folded table (issue #306): without the script they stay readable.
        assertThat(page).contains("<details class=\"details\">").contains("<table class=\"chart-details\">").contains("class=\"chart-readout\"")
                .contains("data-label=\"" + longDays(60) + ": €1,000.00\"").contains("data-label=\"" + longDays(30) + ": €2,500.00\"")
                .doesNotContain(": €0.00\"");
        assertThat(count(page, "data-x=")).as("one row for each change").isEqualTo(2);
    }

    /** The page that holds the chart, the balance history, the form to add a balance and an investment's flows (issue #755). */
    private String balancesOf(long account) throws Exception {
        return get("/accounts/" + account + "/balances").body();
    }

    /** The page that holds edit, archive and restore and a debt's lender, terms and kind (issue #755). */
    private String setupOf(long account) throws Exception {
        return get("/accounts/" + account + "/setup").body();
    }

    private static int count(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    @Test
    void anAccountWithBalancesOfOnlyOneDayHasNoChartAndSaysWhy() throws Exception {
        long account = createAccount("One Day Only", "private", "current", "");
        post("/accounts/" + account + "/balances", Map.of("amount", "10,00", "date", days(2)));
        post("/accounts/" + account + "/balances", Map.of("amount", "20,00", "date", days(2)));

        String page = balancesOf(account);

        assertThat(page).contains("A chart needs balances from two different days.").doesNotContain("<svg");
    }

    @Test
    void aDebtChartSaysItShowsWhatIsOwedAndAnArchivedAccountKeepsItsChart() throws Exception {
        long loan = createAccount("Chart Loan", "private", "debt", "");
        post("/accounts/" + loan + "/balances", Map.of("amount", "5000,00", "date", days(40)));
        post("/accounts/" + loan + "/balances", Map.of("amount", "4500,00", "date", days(5)));

        assertThat(balancesOf(loan)).contains("amount owed: lowest €4,500.00, highest €5,000.00").contains("class=\"line-chart owed\"")
                .contains("Amount owed").contains(": €5,000.00 owed\"").contains(": €4,500.00 owed\"");

        assertThat(post("/accounts/" + loan + "/archive", Map.of()).statusCode()).isEqualTo(302);
        assertThat(balancesOf(loan)).contains("<svg").contains("amount owed");
    }

    @Test
    void theOwnerAddsAccountsEntersBalancesCorrectsOneAndSeesThemOnTheOverview() throws Exception {
        long everyday = createAccount("Everyday", "private", "current", "NL51XMPL0000000001");
        long loan = createAccount("Example Loan", "private", "debt", "NL67XMPL0000000004");
        long shop = createAccount("Corner Shop Account", "business", "current", "");

        assertThat(post("/accounts/" + everyday + "/balances", Map.of("amount", "100,00", "date", days(20))).statusCode()).isEqualTo(302);
        assertThat(post("/accounts/" + everyday + "/balances", Map.of("amount", "1.234,56", "date", days(3))).statusCode()).isEqualTo(302);
        assertThat(post("/accounts/" + everyday + "/balances", Map.of("amount", "250.00", "date", days(0))).statusCode()).isEqualTo(302);
        assertThat(post("/accounts/" + loan + "/balances", Map.of("amount", "5000,00", "date", days(1))).statusCode()).isEqualTo(302);

        String history = balancesOf(everyday);
        assertThat(history).contains("€100.00").contains("€1,234.56").contains("€250.00");
        // The chart above the list names the lowest and the highest amount (issue #123): the order is the order of the list after it.
        String list = history.substring(history.indexOf("</figure>"));
        assertThat(list.indexOf("€250.00")).isLessThan(list.indexOf("€1,234.56"));
        assertThat(list.indexOf("€1,234.56")).isLessThan(list.indexOf("€100.00"));

        // Correct the middle entry (its edit link is on the page).
        Matcher edit = Pattern.compile("/accounts/" + everyday + "/balances/(\\d+)/edit").matcher(history);
        assertThat(edit.find()).isTrue();
        edit.find(); // the second link is the middle entry (newest first)
        String entryId = edit.group(1);
        HttpResponse<String> form = get("/accounts/" + everyday + "/balances/" + entryId + "/edit");
        assertThat(form.statusCode()).isEqualTo(200);
        assertThat(form.body()).contains("1234.56");
        assertThat(post("/accounts/" + everyday + "/balances/" + entryId, Map.of("amount", "1.300,00", "date", days(3))).statusCode()).isEqualTo(302);

        String corrected = balancesOf(everyday);
        assertThat(corrected).contains("€1,300.00").doesNotContain("€1,234.56");

        String overview = get("/").body();
        assertThat(overview).doesNotContain("No accounts yet");
        assertThat(overview).contains("Private").contains("Business").contains("Everyday").contains("Corner Shop Account");
        assertThat(overview.indexOf("Private")).isLessThan(overview.indexOf("Business"));
        assertThat(overview).contains("€250.00").contains("as of " + longDays(0)).contains("(today)");
        assertThat(overview).contains("owes €5,000.00").contains("(yesterday)");
        assertThat(overview).contains("No balance yet"); // the business account has none
        assertThat(overview).doesNotContain("€1,300.00"); // only the latest balance of an account is shown
        assertThat(get("/accounts/" + shop).statusCode()).isEqualTo(200);
    }

    @Test
    void anAmountShownAsOwedIsNeverShownAsAvailableMoney() throws Exception {
        long loan = createAccount("Another Loan", "private", "debt", "");
        post("/accounts/" + loan + "/balances", Map.of("amount", "777,00", "date", days(0)));

        String body = get("/accounts/" + loan).body();

        assertThat(body).contains("owes €777.00");
        assertThat(body.replace("owes €777.00", "").replace("Owes €777.00", "")).doesNotContain("€777.00");
    }

    @Test
    void anAmbiguousAmountIsRefusedWithAMessageAndNothingIsStored() throws Exception {
        long id = createAccount("Ambiguity Account", "private", "current", "");

        HttpResponse<String> response = post("/accounts/" + id + "/balances", Map.of("amount", "1,234", "date", days(0)));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("This could be thousands or decimals");
        assertThat(response.body()).contains("value=\"1,234\""); // what was typed is shown again
        assertThat(balancesOf(id)).contains("No balances entered yet.");
    }

    @Test
    void aBalanceFromTheFutureIsRefused() throws Exception {
        long id = createAccount("Future Account", "private", "current", "");

        HttpResponse<String> response = post("/accounts/" + id + "/balances",
                Map.of("amount", "10", "date", LocalDate.now().plusDays(2).toString()));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("A balance cannot be from the future.");
        assertThat(balancesOf(id)).contains("No balances entered yet.");
    }

    @Test
    void aSecondAccountWithTheSameIbanIsRefusedButTheSameNameIsAllowed() throws Exception {
        createAccount("Twin", "private", "current", "NL94XMPL0000000003");

        HttpResponse<String> duplicate = post("/accounts", Map.of("name", "Different", "scope", "private", "kind", "current", "iban", "NL94 XMPL 0000 0000 03"));

        assertThat(duplicate.statusCode()).isEqualTo(400);
        assertThat(duplicate.body()).contains("Another account already has this IBAN.").contains("value=\"Different\"");
        createAccount("Twin", "business", "current", "");
    }

    @Test
    void anAccountCanBeRenamedMovedAndArchivedAndRestoredButNeverDeleted() throws Exception {
        long id = createAccount("Old Name", "private", "current", "");
        post("/accounts/" + id + "/balances", Map.of("amount", "42,00", "date", days(0)));

        assertThat(post("/accounts/" + id, Map.of("name", "New Name", "scope", "business", "kind", "savings", "iban", "")).statusCode()).isEqualTo(302);
        String page = get("/accounts/" + id).body();
        assertThat(page).contains("New Name").contains("Business").contains("Savings").doesNotContain("Old Name");

        assertThat(post("/accounts/" + id + "/archive", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).doesNotContain("New Name");
        String accounts = get("/accounts").body();
        assertThat(accounts).contains("Archived accounts").contains("New Name").contains("€42.00");
        assertThat(get("/accounts/" + id).body()).contains("€42.00").contains("This account is archived");
        assertThat(post("/accounts/" + id + "/balances", Map.of("amount", "1", "date", days(0))).statusCode()).isEqualTo(400);

        assertThat(post("/accounts/" + id + "/restore", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).contains("New Name");

        assertThat(post("/accounts/" + id + "/delete", Map.of()).statusCode()).isIn(404, 405);
        assertThat(CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/accounts/" + id)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isIn(404, 405);
    }

    @Test
    void aBalanceCanBeRemovedFromItsEditPage() throws Exception {
        long id = createAccount("Removal Account", "private", "current", "");
        post("/accounts/" + id + "/balances", Map.of("amount", "10", "date", days(1)));
        post("/accounts/" + id + "/balances", Map.of("amount", "20", "date", days(0)));
        String page = balancesOf(id);
        Matcher edit = Pattern.compile("/accounts/" + id + "/balances/(\\d+)/edit").matcher(page);
        assertThat(edit.find()).isTrue();

        assertThat(post("/accounts/" + id + "/balances/" + edit.group(1) + "/remove", Map.of()).statusCode()).isEqualTo(302);

        String after = balancesOf(id);
        assertThat(after).contains("€10.00").doesNotContain("€20.00");
    }

    @Test
    void unknownAccountsAndEntriesAreNotFound() throws Exception {
        assertThat(get("/accounts/99999").statusCode()).isEqualTo(404);
        assertThat(get("/accounts/99999/edit").statusCode()).isEqualTo(404);
        long id = createAccount("Known", "private", "current", "");
        assertThat(get("/accounts/" + id + "/balances/99999/edit").statusCode()).isEqualTo(404);
    }

    @Test
    void aChangeRequestFromAnotherSiteIsRefusedButReadingIsNot() throws Exception {
        HttpResponse<String> crossSite = post("/accounts", Map.of("name", "Forged", "scope", "private", "kind", "current", "iban", ""),
                "Sec-Fetch-Site", "cross-site");
        HttpResponse<String> sameSite = post("/accounts", Map.of("name", "Genuine", "scope", "private", "kind", "current", "iban", ""),
                "Sec-Fetch-Site", "same-origin");

        assertThat(crossSite.statusCode()).isEqualTo(403);
        assertThat(sameSite.statusCode()).isEqualTo(302);
        assertThat(get("/accounts").body()).doesNotContain("Forged").contains("Genuine");
    }

    @Test
    void aChangeRequestWithoutAPageOfOursIsAcceptedButSameSiteIsNot() throws Exception {
        Map<String, String> form = Map.of("name", "Header Check", "scope", "private", "kind", "current", "iban", "");

        assertThat(post("/accounts", form, "Sec-Fetch-Site", "none").statusCode()).isEqualTo(302);
        assertThat(post("/accounts", form, "Sec-Fetch-Site", "same-site").statusCode()).isEqualTo(403);
    }

    @Test
    void anUnknownAccountShowsAPageWithAWayBackNotRawJson() throws Exception {
        HttpResponse<String> response = CLIENT.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/accounts/99999")).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("Page not found").contains("Back to the overview").doesNotContain("\"timestamp\"");
    }

    private long investmentWithValues() throws Exception {
        long fund = createAccount("Chart Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/balances", Map.of("amount", "1.100,00", "date", days(60)));
        post("/accounts/" + fund + "/balances", Map.of("amount", "900,00", "date", days(5)));
        return fund;
    }

    @Test
    void anInvestmentAccountShowsThePutInTheGainOrLossAndTwoLinesOnItsChart() throws Exception {
        long fund = investmentWithValues();
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "1.000,00", "direction", "deposit", "date", days(90))).statusCode())
                .isEqualTo(302);
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "200,00", "direction", "withdrawal", "date", days(80))).statusCode())
                .isEqualTo(302);
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "50,00", "direction", "deposit", "date", days(2))).statusCode())
                .isEqualTo(302);

        // The figures are on the overview, the flows and the chart on Balances over time (issue #755).
        String page = get("/accounts/" + fund).body();
        String balances = balancesOf(fund);

        assertThat(page).contains("Put in: €850.00").contains("Put in up to " + longDays(5) + ": €800.00");
        assertThat(balances).doesNotContain("??").contains(">Deposit</option>").contains(">Withdrawal</option>");
        assertThat(page).contains("Gain or loss at " + longDays(5) + ": €100.00");
        assertThat(page).contains("Simple return: 12.5%").contains("not per year");
        assertThat(page).contains("Since " + longDays(5) + ": €50.00 put in");
        assertThat(balances).contains("Deposit").contains("Withdrawal").contains("class=\"put-in\"").contains("Dashed line: amount put in.")
                .contains("<th scope=\"col\">Put in</th>");
        assertThat(page).doesNotContain("style=\"").doesNotContain("class=\"put-in\"");
        assertThat(balances).doesNotContain("style=\"");
    }

    @Test
    void aValueWithNoDepositsEnteredYetShowsNoGainNotTheWholeValue() throws Exception {
        long fund = createAccount("Upgraded Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/balances", Map.of("amount", "5.000,00", "date", days(3)));

        String page = get("/accounts/" + fund).body();

        assertThat(page).contains("Nothing put in entered yet.").contains("No gain or loss yet")
                .doesNotContain("Gain or loss at").doesNotContain("Simple return");

        post("/accounts/" + fund + "/flows", Map.of("amount", "100,00", "direction", "deposit", "date", days(1)));
        assertThat(get("/accounts/" + fund).body()).contains("No gain or loss yet").doesNotContain("Gain or loss at");
    }

    @Test
    void aLossShowsAsNegativeAndAnOldValueIsMarkedStale() throws Exception {
        long fund = createAccount("Loss Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/flows", Map.of("amount", "1000,00", "direction", "deposit", "date", days(300)));
        post("/accounts/" + fund + "/balances", Map.of("amount", "900,00", "date", days(200)));

        String page = get("/accounts/" + fund).body();

        assertThat(page).contains("Gain or loss at " + longDays(200) + ": -€100.00").contains("Simple return: -10.0%");
        assertThat(page).contains("class=\"stale\"");
    }

    @Test
    void withoutAValueThePageSaysThereIsNoGainAndShowsNoZero() throws Exception {
        long fund = createAccount("Valueless Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/flows", Map.of("amount", "100,00", "direction", "deposit", "date", days(3)));

        String page = get("/accounts/" + fund).body();

        assertThat(page).contains("Put in: €100.00").contains("there is no gain or loss until a value is entered")
                .doesNotContain("Gain or loss at").doesNotContain("Simple return");
    }

    @Test
    void aRefusedFlowIsShownAgainWithItsReason() throws Exception {
        long fund = createAccount("Refusing Fund " + System.nanoTime(), "private", "investment", "");
        long savings = createAccount("Not A Fund " + System.nanoTime(), "private", "savings", "");

        HttpResponse<String> zero = post("/accounts/" + fund + "/flows", Map.of("amount", "0", "direction", "deposit", "date", days(1)));
        assertThat(zero.statusCode()).isEqualTo(400);
        assertThat(zero.body()).contains("The amount cannot be zero.").doesNotContain("??");
        assertThat(zero.body().indexOf("The amount cannot be zero.", zero.body().indexOf("Deposits and withdrawals"))).as("the reason sits in the deposit form").isPositive();
        HttpResponse<String> signed = post("/accounts/" + fund + "/flows", Map.of("amount", "-5", "direction", "deposit", "date", days(1)));
        assertThat(signed.statusCode()).isEqualTo(400);
        assertThat(signed.body()).contains("without a sign");
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "5", "direction", "deposit", "date", LocalDate.now().plusDays(1).toString()))
                .statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "5", "direction", "sideways", "date", days(1))).statusCode())
                .isEqualTo(400);
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "abc", "direction", "deposit", "date", days(1))).statusCode())
                .isEqualTo(400);
        assertThat(post("/accounts/" + savings + "/flows", Map.of("amount", "5", "direction", "deposit", "date", days(1))).statusCode())
                .isEqualTo(400);
        assertThat(get("/accounts/" + savings).body()).doesNotContain("Deposits and withdrawals");

        post("/accounts/" + fund + "/archive", Map.of());
        assertThat(post("/accounts/" + fund + "/flows", Map.of("amount", "5", "direction", "deposit", "date", days(1))).statusCode())
                .isEqualTo(400);
    }

    @Test
    void aFlowIsCorrectedAndRemovedOnItsOwnPageAndAnotherAccountsFlowIsNotFound() throws Exception {
        long fund = createAccount("Editing Fund " + System.nanoTime(), "private", "investment", "");
        long other = createAccount("Other Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/flows", Map.of("amount", "100,00", "direction", "deposit", "date", days(10)));
        String page = balancesOf(fund);
        Matcher flow = Pattern.compile("/accounts/" + fund + "/flows/(\\d+)/edit").matcher(page);
        assertThat(flow.find()).isTrue();
        String flowId = flow.group(1);

        assertThat(get("/accounts/" + fund + "/flows/" + flowId + "/edit").body()).contains("Correct a deposit or withdrawal").contains("100.00")
                .doesNotContain("??").contains("<span>Withdrawal</span>");
        assertThat(get("/accounts/" + other + "/flows/" + flowId + "/edit").statusCode()).isEqualTo(404);
        assertThat(post("/accounts/" + other + "/flows/" + flowId + "/remove", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/accounts/" + other + "/flows/" + flowId, Map.of("amount", "1", "direction", "deposit", "date", days(1))).statusCode())
                .isEqualTo(404);

        assertThat(post("/accounts/" + fund + "/flows/" + flowId, Map.of("amount", "40,00", "direction", "withdrawal", "date", days(9))).statusCode())
                .isEqualTo(302);
        assertThat(get("/accounts/" + fund).body()).contains("Put in: -€40.00");
        assertThat(post("/accounts/" + fund + "/flows/" + flowId, Map.of("amount", "0", "direction", "deposit", "date", days(9))).statusCode())
                .isEqualTo(400);

        assertThat(post("/accounts/" + fund + "/flows/" + flowId + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(balancesOf(fund)).contains("No deposits or withdrawals entered yet.");
    }

    private long transfer(long account, int daysAgo, long cents, String iban) {
        long id = jdbc.sql("select coalesce(max(id), 0) + 1 from transactions").query(Long.class).single();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                        + "raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, 'booked', 'csv', ?, 1, 'raw line', '2026-01-01T10:00:00Z', "
                        + "'2026-01-01T10:00:00Z')")
                .params(id, account, days(daysAgo), cents, iban, "page" + id).update();
        return id;
    }

    @Test
    void aTransferToAnInvestmentAccountIsProposedAndTheOwnerConfirmsLinksOrRejectsIt() throws Exception {
        long current = createAccount("Proposals Current", "private", "current", "NL51XMPL0000000901");
        long fund = createAccount("Proposals Fund", "private", "investment", "NL24XMPL0000000902");
        long toConfirm = transfer(current, 10, -12_300, "NL24XMPL0000000902");
        long toLink = transfer(current, 20, -5_000, "NL24XMPL0000000902");
        long toReject = transfer(current, 30, 4_000, "NL24XMPL0000000902");
        transfers.recognise();
        post("/accounts/" + fund + "/flows", Map.of("amount", "50,00", "direction", "deposit", "date", days(22)));
        String flowId = Pattern.compile("/accounts/" + fund + "/flows/(\\d+)/edit").matcher(balancesOf(fund)).results()
                .findFirst().orElseThrow().group(1);

        String page = get("/accounts/" + fund).body();

        assertThat(page).contains("id=\"flow-proposals\"").contains("Proposed from transfers").contains("Nothing counts until you confirm it.")
                .contains("with Proposals Current").contains("€123.00").contains("€40.00").contains(longDays(10))
                .contains("You already entered €50.00 on " + longDays(22) + ". Is it the same money?").contains("Not a deposit or withdrawal")
                .doesNotContain("??").contains("Put in: €50.00");
        assertThat(page).contains("/accounts/" + fund + "/flow-proposals/" + toConfirm + "/confirm");

        assertThat(post("/accounts/" + fund + "/flow-proposals/" + toConfirm + "/confirm", Map.of()).statusCode()).isEqualTo(302);
        // The one with a typed flow beside it is not counted twice by accident: the plain answer is refused.
        HttpResponse<String> refused = post("/accounts/" + fund + "/flow-proposals/" + toLink + "/confirm", Map.of());
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("already entered something that looks like the same money");
        assertThat(post("/accounts/" + fund + "/flow-proposals/" + toLink + "/link", Map.of("flow", flowId)).statusCode()).isEqualTo(302);
        assertThat(post("/accounts/" + fund + "/flow-proposals/" + toReject + "/reject", Map.of()).statusCode()).isEqualTo(302);

        String after = get("/accounts/" + fund).body();
        assertThat(after).doesNotContain("id=\"flow-proposals\"").contains("Put in: €173.00");
        assertThat(balancesOf(fund)).contains("from a transaction").contains("id=\"flow-rejections\"").contains("Transfers you said are not deposits or withdrawals");
        assertThat(post("/accounts/" + fund + "/flow-proposals/" + toConfirm + "/confirm", Map.of()).statusCode()).isEqualTo(400);

        assertThat(post("/accounts/" + fund + "/flow-proposals/" + toReject + "/undo", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/accounts/" + fund).body()).contains("id=\"flow-proposals\"").doesNotContain("id=\"flow-rejections\"");
    }

    @Test
    void aProposalOfAnotherAccountIsRefusedAndTheCurrentAccountPageShowsNone() throws Exception {
        long current = createAccount("Refusing Current", "private", "current", "NL51XMPL0000000911");
        long fund = createAccount("Refusing Fund", "private", "investment", "NL24XMPL0000000912");
        long other = createAccount("Refusing Other Fund", "private", "investment", "");
        long out = transfer(current, 5, -1_000, "NL24XMPL0000000912");
        transfers.recognise();

        assertThat(post("/accounts/" + other + "/flow-proposals/" + out + "/confirm", Map.of()).statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + other + "/flow-proposals/" + out + "/reject", Map.of()).statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + fund + "/flow-proposals/" + out + "/link", Map.of("flow", "999")).statusCode()).isEqualTo(400);
        assertThat(get("/accounts/" + current).body()).doesNotContain("flow-proposals");
        assertThat(get("/accounts/" + fund).body()).contains("id=\"flow-proposals\"");
    }

    @Test
    void anInvestmentAccountWithFlowsCannotChangeItsKind() throws Exception {
        long fund = createAccount("Fixed Kind Fund " + System.nanoTime(), "private", "investment", "");
        post("/accounts/" + fund + "/flows", Map.of("amount", "100,00", "direction", "deposit", "date", days(10)));

        HttpResponse<String> response = post("/accounts/" + fund, Map.of("name", "Fixed Kind Fund", "scope", "private", "kind", "savings", "iban", ""));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("deposits or withdrawals entered");
    }

    @Test
    void anAccountThatIsNotAnInvestmentHasNoSecondLine() throws Exception {
        long saving = createAccount("Plain Savings " + System.nanoTime(), "private", "savings", "");
        post("/accounts/" + saving + "/balances", Map.of("amount", "1.000,00", "date", days(20)));
        post("/accounts/" + saving + "/balances", Map.of("amount", "1.100,00", "date", days(5)));

        assertThat(balancesOf(saving)).contains("<svg").doesNotContain("class=\"put-in\"").doesNotContain("amount put in");
    }

    // ----- the terms and payoff of a debt (issue #125)

    private long debtWithBalance(String amount, int daysAgo) throws Exception {
        long loan = createAccount("Debt Loan " + System.nanoTime(), "private", "debt", "");
        post("/accounts/" + loan + "/balances", Map.of("amount", amount, "date", days(daysAgo)));
        return loan;
    }

    private HttpResponse<String> terms(long account, String kind, String from, String rate, String payment) throws Exception {
        return post("/accounts/" + account + "/terms", Map.of("kind", kind, "from", from, "rate", rate, "payment", payment));
    }

    @Test
    void aNewDebtPageAsksForABalanceAndTermsAndOffersBothKindsAndNoOtherAccountDoes() throws Exception {
        long loan = createAccount("Empty Debt " + System.nanoTime(), "private", "debt", "");
        long saving = createAccount("No Debt " + System.nanoTime(), "private", "savings", "");

        String page = get("/accounts/" + loan).body();
        String setup = setupOf(loan);

        assertThat(page).contains("Debt terms and payoff").contains("No balance entered yet").contains("No kind chosen yet").doesNotContain("??");
        assertThat(setup).contains("No terms entered yet").contains(">General loan</option>").contains(">Student loan</option>").doesNotContain("??");
        assertThat(page).doesNotContain("Paid off in").doesNotContain("Interest in ");
        assertThat(get("/accounts/" + saving).body()).doesNotContain("Debt terms and payoff");
    }

    @Test
    void aGeneralLoanShowsItsKindTermsPayoffAndInterestEachWithTheDateOfTheBalance() throws Exception {
        long loan = debtWithBalance("10.000,00", 10);
        assertThat(terms(loan, "general", days(400), "6", "200,00").statusCode()).isEqualTo(302);

        String page = get("/accounts/" + loan).body();

        String on = longDays(10);
        assertThat(page).contains("Kind of debt: General loan").contains("A general loan has a fixed monthly payment.");
        assertThat(setupOf(loan)).contains("From " + longDays(400) + ": 6.000% a year, €200.00 a month");
        assertThat(page).contains("Owes €10,000.00 (the remaining balance), from the balance of " + on);
        assertThat(page).contains("Interest in " + LocalDate.now().getYear());
        assertThat(page).contains("Paid off in ").contains(" with the current terms, calculated from the balance of " + on);
        assertThat(page).contains("Interest still to pay: €").contains(", with the current terms, calculated from the balance of " + on);
        assertThat(page).contains("calculated from the balances and terms you entered").doesNotContain("??").doesNotContain("style=\"");
        assertThat(page).as("a fresh balance is not marked").doesNotContain("class=\"stale\"");
        assertThat(setupOf(loan)).as("the kind is chosen with the first terms only").doesNotContain("id=\"termsKind\"").contains("id=\"debtKind\"");
    }

    @Test
    void everyFigureOfAnOldBalanceCarriesTheStaleMark() throws Exception {
        long loan = debtWithBalance("10.000,00", 150); // the limit of a debt is 100 days
        terms(loan, "general", days(400), "6", "200,00");

        String page = get("/accounts/" + loan).body();

        assertThat(page).contains("Owes €10,000.00 (the remaining balance), from the balance of " + longDays(150));
        int marks = page.split("class=\"stale\"", -1).length - 1;
        // the figures of the debt section (owed, two years of interest at most, payoff, still to pay) plus the balance of the page itself
        assertThat(marks).isGreaterThanOrEqualTo(4);
    }

    @Test
    void aPaymentThatDoesNotCoverTheInterestAPauseWithNoEndAndAPayoffBeyondThirtyFiveYearsShowNoDate() throws Exception {
        long short1 = debtWithBalance("10.000,00", 10);
        terms(short1, "general", days(400), "6", "40,00");
        String doesNotCover = get("/accounts/" + short1).body();
        assertThat(doesNotCover).contains("The payment does not cover the interest").contains("no date").doesNotContain("Paid off in");

        long paused = debtWithBalance("10.000,00", 10);
        terms(paused, "student", days(400), "6", "100,00");
        terms(paused, "student", days(30), "6", "0");
        assertThat(get("/accounts/" + paused).body()).contains("Paused, no end entered").doesNotContain("Paid off in");
        assertThat(setupOf(paused)).contains("From " + longDays(30) + ": 6.000% a year, paused: no payment");

        long slow = debtWithBalance("100.000,00", 10);
        terms(slow, "general", days(400), "6", "500,01");
        assertThat(get("/accounts/" + slow).body()).contains("Not paid off within 35 years").doesNotContain("Paid off in");
    }

    @Test
    void aBalanceOfNothingOwedIsPaidOff() throws Exception {
        long loan = debtWithBalance("0,00", 10);
        terms(loan, "general", days(400), "6", "200,00");

        assertThat(get("/accounts/" + loan).body()).contains("Nothing is owed: paid off").doesNotContain("Paid off in");
    }

    @Test
    void aNewBalanceFromTheLenderShowsHowFarItIsFromTheCalculation() throws Exception {
        long loan = debtWithBalance("10.000,00", 300);
        post("/accounts/" + loan + "/balances", Map.of("amount", "9.000,00", "date", days(100)));
        terms(loan, "general", days(400), "6", "200,00");

        String page = get("/accounts/" + loan).body();

        assertThat(page).contains("The balance of " + longDays(100) + " differs from what the calculation expected by ")
                .contains("The balance from the lender counts");
    }

    @Test
    void aRefusedTermsFormIsShownAgainWithItsReasonInTheDebtSection() throws Exception {
        long loan = debtWithBalance("1.000,00", 10);
        long saving = createAccount("No Terms Here " + System.nanoTime(), "private", "savings", "");

        HttpResponse<String> badRate = terms(loan, "general", days(5), "6%", "100,00");
        assertThat(badRate.statusCode()).isEqualTo(400);
        assertThat(badRate.body()).contains("The rate is not a number").doesNotContain("??");
        assertThat(badRate.body()).as("the browser scrolls to the form that was refused").contains("autofocus");
        assertThat(setupOf(loan)).as("no autofocus on a plain page").doesNotContain("autofocus");
        assertThat(badRate.body().indexOf("The rate is not a number", badRate.body().indexOf("<section id=\"terms\""))).as("the reason sits in the terms form")
                .isPositive();
        assertThat(terms(loan, "general", days(5), "2.5655", "100,00").body()).contains("at most three decimals");
        assertThat(terms(loan, "general", days(5), "-2", "100,00").body()).contains("without a sign");
        assertThat(terms(loan, "general", days(5), "101", "100,00").body()).contains("cannot be above 100");
        assertThat(terms(loan, "general", days(5), "", "100,00").body()).contains("Enter the yearly interest rate");
        assertThat(terms(loan, "general", days(5), "6", "-1,00").body()).contains("cannot be negative");
        assertThat(terms(loan, "general", days(5), "6", "abc").statusCode()).isEqualTo(400);
        assertThat(terms(loan, "general", days(5), "6", "0").body()).contains("Only a student loan can pause");
        assertThat(terms(loan, "general", "", "6", "100,00").body()).contains("Enter the day the terms apply from");
        assertThat(terms(loan, "", days(5), "6", "100,00").body()).contains("Choose the kind of debt with the first terms");
        assertThat(terms(loan, "mortgage", days(5), "6", "100,00").body()).contains("Choose a general loan or a student loan");
        assertThat(terms(saving, "general", days(5), "6", "100,00").statusCode()).isEqualTo(400); // no form for it on its page
        assertThat(setupOf(loan)).contains("No terms entered yet.");

        assertThat(terms(loan, "general", days(5), "2,565", "100,00").statusCode()).isEqualTo(302);
        assertThat(terms(loan, "general", days(5), "3", "100,00").body()).contains("already entered");
        assertThat(setupOf(loan)).contains("2.565% a year");
    }

    @Test
    void termsAreCorrectedAndRemovedOnTheirOwnPageAndAnotherAccountsTermsAreNotFound() throws Exception {
        long loan = debtWithBalance("10.000,00", 10);
        long other = debtWithBalance("500,00", 10);
        terms(loan, "general", days(400), "6", "200,00");
        String page = setupOf(loan);
        Matcher row = Pattern.compile("/accounts/" + loan + "/terms/(\\d+)/edit").matcher(page);
        assertThat(row.find()).isTrue();
        String termsId = row.group(1);

        assertThat(get("/accounts/" + loan + "/terms/" + termsId + "/edit").body()).contains("Correct the terms").contains("6.000").contains("200.00")
                .doesNotContain("??");
        assertThat(get("/accounts/" + other + "/terms/" + termsId + "/edit").statusCode()).isEqualTo(404);
        assertThat(post("/accounts/" + other + "/terms/" + termsId + "/remove", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/accounts/" + other + "/terms/" + termsId, Map.of("from", days(1), "rate", "1", "payment", "1")).statusCode()).isEqualTo(404);

        String before = get("/accounts/" + loan).body();
        assertThat(post("/accounts/" + loan + "/terms/" + termsId, Map.of("from", days(400), "rate", "2,5", "payment", "300,00")).statusCode())
                .isEqualTo(302);
        String after = get("/accounts/" + loan).body();
        assertThat(setupOf(loan)).contains("From " + longDays(400) + ": 2.500% a year, €300.00 a month").doesNotContain("6.000% a year");
        assertThat(after.substring(after.indexOf("Interest still to pay"), after.indexOf("Interest still to pay") + 40))
                .isNotEqualTo(before.substring(before.indexOf("Interest still to pay"), before.indexOf("Interest still to pay") + 40));
        assertThat(post("/accounts/" + loan + "/terms/" + termsId, Map.of("from", days(400), "rate", "abc", "payment", "300")).statusCode()).isEqualTo(400);

        assertThat(post("/accounts/" + loan + "/terms/" + termsId + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(setupOf(loan)).contains("No terms entered yet.");
        assertThat(get("/accounts/" + loan).body()).doesNotContain("Paid off in");
    }

    @Test
    void theKindOfADebtChangesButNotToGeneralWhileAPauseIsEnteredAndNotAwayFromDebtWithTerms() throws Exception {
        long loan = debtWithBalance("10.000,00", 10);
        terms(loan, "student", days(400), "2", "100,00");
        terms(loan, "student", days(30), "2", "0");

        HttpResponse<String> refused = post("/accounts/" + loan + "/debt-kind", Map.of("kind", "general"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("A general loan has a fixed payment, but a pause");
        assertThat(post("/accounts/" + loan + "/debt-kind", Map.of("kind", "mortgage")).statusCode()).isEqualTo(400);

        long plain = createAccount("Kind Loan " + System.nanoTime(), "private", "debt", "");
        terms(plain, "general", days(400), "2", "100,00");
        assertThat(post("/accounts/" + plain + "/debt-kind", Map.of("kind", "student")).statusCode()).isEqualTo(302);
        assertThat(get("/accounts/" + plain).body()).contains("Kind of debt: Student loan");

        HttpResponse<String> away = post("/accounts/" + plain, Map.of("name", "Kind Loan", "scope", "private", "kind", "savings", "iban", ""));
        assertThat(away.statusCode()).isEqualTo(400);
        assertThat(away.body()).contains("kind of debt and terms entered");
    }

    @Test
    void anArchivedDebtOffersNoTermsFormAndRefusesTerms() throws Exception {
        long loan = debtWithBalance("10.000,00", 10);
        terms(loan, "general", days(400), "6", "200,00");
        post("/accounts/" + loan + "/archive", Map.of());

        String page = setupOf(loan);

        assertThat(page).contains("Restore the account to enter or change terms.").doesNotContain("Add terms").contains("From " + longDays(400));
        assertThat(terms(loan, "general", days(10), "6", "200,00").statusCode()).isEqualTo(400);
    }

    @Test
    void everyReasonTheDomainCanRefuseWithHasAMessage() throws IOException {
        Properties messages = new Properties();
        try (var in = Files.newBufferedReader(Path.of("src/main/resources/messages.properties"))) {
            messages.load(in);
        }
        for (AccountException.Reason reason : AccountException.Reason.values()) {
            assertThat(messages).containsKey(AccountsController.errorKey(new AccountException(reason)));
        }
        for (AmountFormatException.Reason reason : AmountFormatException.Reason.values()) {
            assertThat(messages).containsKey(AccountsController.errorKey(new AmountFormatException(reason)));
        }
        for (finances.accounts.InvestmentException.Reason reason : finances.accounts.InvestmentException.Reason.values()) {
            assertThat(messages).containsKey(AccountsController.errorKey(new finances.accounts.InvestmentException(reason)));
        }
        for (finances.accounts.DebtException.Reason reason : finances.accounts.DebtException.Reason.values()) {
            assertThat(messages).containsKey(AccountsController.errorKey(new finances.accounts.DebtException(reason)));
        }
    }

    @Test
    void thePagesFitAPhoneAndSupportDarkMode() throws Exception {
        for (String path : new String[] {"/", "/accounts", "/accounts/new"}) {
            assertThat(get(path).body()).contains("name=\"viewport\"").contains("name=\"color-scheme\"");
        }
        assertThat(get("/app.css").body()).contains("prefers-color-scheme: dark");
    }

    // ----- the list and the account page in the new style (issue #315)

    /** The opening tag of the element with this id, to look at its attributes. */
    private static String tagOf(String page, String id) {
        int at = page.indexOf("id=\"" + id + "\"");
        assertThat(at).as("an element with id " + id).isNotNegative();
        return page.substring(page.lastIndexOf('<', at), page.indexOf('>', at) + 1);
    }

    @Test
    void theAccountListGroupsByScopeThenKindShowsADebtAsOwedAndFoldsTheArchivedOnes() throws Exception {
        createAccount("Kinds Current", "private", "current", "");
        long debt = createAccount("Kinds Debt", "private", "debt", "");
        createAccount("Kinds Shop", "business", "current", "");
        long old = createAccount("Kinds Old", "private", "savings", "");
        post("/accounts/" + debt + "/balances", Map.of("amount", "777,00", "date", days(0)));
        post("/accounts/" + old + "/archive", Map.of());

        String page = get("/accounts").body();

        int privateAt = page.indexOf("<h2>Private</h2>");
        int businessAt = page.indexOf("<h2>Business</h2>");
        assertThat(privateAt).isNotNegative();
        assertThat(businessAt).isGreaterThan(privateAt);
        String privateScope = page.substring(privateAt, businessAt);
        assertThat(privateScope.indexOf("<h3>Current</h3>")).isNotNegative().isLessThan(privateScope.indexOf("<h3>Debt</h3>"));
        assertThat(privateScope.indexOf("Kinds Current")).isGreaterThan(privateScope.indexOf("<h3>Current</h3>"));
        assertThat(privateScope.indexOf("Kinds Debt")).isGreaterThan(privateScope.indexOf("<h3>Debt</h3>"));
        assertThat(privateScope).contains("owes €777.00");
        assertThat(page.indexOf("Kinds Shop")).isGreaterThan(businessAt);

        // The archived account is only in the fold, which is closed and counts what is inside.
        int foldAt = page.indexOf("id=\"archived-accounts\"");
        assertThat(foldAt).isNotNegative();
        assertThat(tagOf(page, "archived-accounts")).doesNotContain("open");
        assertThat(page.indexOf("Kinds Old")).isGreaterThan(foldAt);
        assertThat(page.indexOf("Kinds Current")).isLessThan(foldAt);
        assertThat(page).containsPattern("Archived accounts \\(\\d+\\)").doesNotContain("??").doesNotContain("style=\"");
    }

    @Test
    void theAccountPageLeadsWithTheNewestBalanceAndBalancesOverTimeHoldsTheChartAndTheUnfoldedHistory() throws Exception {
        long saving = createAccount("Lead Savings", "private", "savings", "");
        post("/accounts/" + saving + "/balances", Map.of("amount", "1.000,00", "date", days(10)));
        post("/accounts/" + saving + "/balances", Map.of("amount", "2.500,00", "date", days(0)));

        String overview = get("/accounts/" + saving).body();
        String page = balancesOf(saving);

        int figure = overview.indexOf("id=\"account-balance\"");
        assertThat(figure).isNotNegative();
        assertThat(overview.substring(figure, overview.indexOf("id=\"account-transactions-heading\""))).contains("€2,500.00").contains("today")
                .doesNotContain("class=\"stale\"");
        assertThat(overview).doesNotContain("<figure class=\"line-chart\"").doesNotContain("id=\"balance-history\"");
        assertThat(page).as("a fresh balance has no stale mark anywhere").doesNotContain("class=\"stale\"");
        assertThat(page.indexOf("<figure class=\"line-chart\"")).isNotNegative().isLessThan(page.indexOf("id=\"balance-history\""));
        // The history is a table, newest first, one Correct link per entry, and it is not a fold any more.
        String history = page.substring(page.indexOf("id=\"balance-history\""));
        assertThat(tagOf(page, "balance-history")).startsWith("<section");
        assertThat(history).contains("<table class=\"balance-history\">");
        assertThat(history.indexOf("€2,500.00")).isLessThan(history.indexOf("€1,000.00"));
        assertThat(count(page, "/balances/")).as("two Correct links").isEqualTo(2);
        // Entering a balance is a form, open, on this page and one tap away from the overview.
        assertThat(tagOf(page, "balance-new")).startsWith("<section");
        assertThat(tagOf(overview, "balance-new")).contains("/accounts/" + saving + "/balances#balance-new");
    }

    @Test
    void aLongBalanceHistoryListsTheNewestOnesAndKeepsEveryOlderOneInAFold() throws Exception {
        long saving = createAccount("Long History Savings", "private", "savings", "");
        for (int ago = 0; ago < 35; ago++) {
            post("/accounts/" + saving + "/balances", Map.of("amount", (100 + ago) + ",00", "date", days(ago)));
        }

        String page = balancesOf(saving);

        String history = page.substring(page.indexOf("id=\"balance-history\""));
        int older = history.indexOf("id=\"balance-history-older\"");
        assertThat(older).isPositive();
        String recent = history.substring(0, older);
        String fold = history.substring(older, history.indexOf("</section>", older));
        assertThat(count(recent, "<tr>")).as("the header and the newest 30").isEqualTo(31);
        assertThat(count(fold, "<tr>")).as("the header and the other 5").isEqualTo(6);
        assertThat(fold).contains("Older balances (5)").doesNotContain("open");
        assertThat(recent).contains("€100.00").doesNotContain("€130.00");
        assertThat(fold).contains("€130.00").contains("€134.00").doesNotContain("€129.00");
        assertThat(count(page, "/balances/")).as("every balance has its Correct link, once").isEqualTo(35);
        long shortAccount = createAccount("Short History Savings", "private", "savings", "");
        post("/accounts/" + shortAccount + "/balances", Map.of("amount", "1,00", "date", days(0)));
        assertThat(balancesOf(shortAccount)).doesNotContain("balance-history-older");
    }

    @Test
    void aStaleBalanceMarksTheKeyFigureAndADebtShowsAsOwed() throws Exception {
        long saving = createAccount("Stale Lead Savings", "private", "savings", "");
        post("/accounts/" + saving + "/balances", Map.of("amount", "10,00", "date", days(200)));
        long loan = debtWithBalance("777,00", 1);

        String stale = get("/accounts/" + saving).body();
        String owed = get("/accounts/" + loan).body();

        int figure = stale.indexOf("id=\"account-balance\"");
        assertThat(stale.substring(figure, stale.indexOf("<h2", figure))).contains("class=\"stale\"");
        assertThat(owed.substring(owed.indexOf("id=\"account-balance\""))).startsWith("id=\"account-balance\"");
        assertThat(owed.substring(owed.indexOf("id=\"account-balance\""), owed.indexOf("id=\"account-debt\""))).contains("owes €777.00");
    }

    @Test
    void anAccountWithoutABalanceShowsNoAmountAndAnArchivedOneHasNoCorrectLink() throws Exception {
        long none = createAccount("Lead Empty", "private", "current", "");
        long archived = createAccount("Lead Archived", "private", "current", "");
        post("/accounts/" + archived + "/balances", Map.of("amount", "5,00", "date", days(0)));
        post("/accounts/" + archived + "/archive", Map.of());

        String empty = get("/accounts/" + none).body();
        String old = get("/accounts/" + archived).body();
        String oldBalances = balancesOf(archived);

        assertThat(empty).contains("No balance yet").doesNotContain("€0.00");
        assertThat(old).contains("€5.00").doesNotContain("/balances/").doesNotContain("id=\"balance-new\"");
        assertThat(oldBalances).contains("€5.00").doesNotContain("/balances/").doesNotContain("id=\"balance-new\"").contains("id=\"balance-history\"");
    }

    @Test
    void aRefusedBalanceShowsItsReasonInsideTheFormAndARefusedFlowAndTermsShowTheirsInTheirSection() throws Exception {
        long saving = createAccount("Refused Savings", "private", "savings", "");
        HttpResponse<String> refused = post("/accounts/" + saving + "/balances", Map.of("amount", "abc", "date", days(0)));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(tagOf(refused.body(), "balance-new")).startsWith("<section");
        String fold = refused.body().substring(refused.body().indexOf("id=\"balance-new\""));
        assertThat(fold.indexOf("role=\"alert\"")).isNotNegative().isLessThan(fold.indexOf("</section>"));

        long fund = investmentWithValues();
        assertThat(balancesOf(fund)).doesNotContain("<details class=\"details\" open");
        HttpResponse<String> flow = post("/accounts/" + fund + "/flows", Map.of("amount", "0", "direction", "deposit", "date", days(1)));
        assertThat(flow.statusCode()).isEqualTo(400);
        String body = flow.body();
        int flows = body.indexOf("Deposits and withdrawals");
        assertThat(body.substring(body.lastIndexOf("<section", flows), flows)).contains("id=\"account-flows\"");
        assertThat(body.indexOf("role=\"alert\"", flows)).isNotNegative();

        long loan = debtWithBalance("1.000,00", 10);
        String terms = terms(loan, "general", days(5), "6%", "100,00").body();
        assertThat(terms.substring(terms.lastIndexOf("<section", terms.indexOf("id=\"terms\"")), terms.indexOf("id=\"terms\"") + 12)).contains("<section id=\"terms\"");
        assertThat(terms.indexOf("role=\"alert\"", terms.indexOf("<section id=\"terms\""))).isNotNegative();
        assertThat(setupOf(loan)).doesNotContain("role=\"alert\"");
    }

    @Test
    void aRefusalIsAlsoShownAtTheTopOfThePageThatHoldsTheFormWithItsLinkToTheField() throws Exception {
        long saving = createAccount("Top Savings", "private", "savings", "");
        long fund = investmentWithValues();
        long loan = debtWithBalance("1.000,00", 10);

        assertThat(get("/accounts/" + saving).body()).doesNotContain("id=\"account-refusal\"");
        assertThat(balancesOf(saving)).doesNotContain("id=\"account-refusal\"");

        String balance = post("/accounts/" + saving + "/balances", Map.of("amount", "abc", "date", days(0))).body();
        String flow = post("/accounts/" + fund + "/flows", Map.of("amount", "0", "direction", "deposit", "date", days(1))).body();
        String terms = terms(loan, "general", days(5), "6%", "100,00").body();
        String lender = post("/accounts/" + loan + "/lender", Map.of("name", "Example Landlord", "iban", "not an iban")).body();

        for (String body : List.of(balance, flow, terms, lender)) {
            int box = body.indexOf("id=\"account-refusal\"");
            assertThat(box).as("the box is on the page").isPositive();
            assertThat(box).as("under the tabs, above the first section").isGreaterThan(body.indexOf("class=\"tabs\""));
            assertThat(box).isLessThan(body.indexOf("<section"));
            String text = body.substring(box, body.indexOf("</p>", box));
            assertThat(text).contains("class=\"error-link\"").contains("Go to the field");
        }
        assertThat(balance.substring(balance.indexOf("id=\"account-refusal\""))).contains("href=\"#amount\"");
        // the box inside the section stays
        assertThat(balance.indexOf("role=\"alert\"", balance.indexOf("id=\"balance-new\""))).isNotNegative();
        assertThat(get("/accounts/" + loan).body()).doesNotContain("id=\"account-refusal\"");
    }

    @Test
    void theKindsOfAnAccountPageAreCardsAndASavingsAccountHasNoDebtOrInvestmentCard() throws Exception {
        long fund = investmentWithValues();
        long loan = debtWithBalance("1.000,00", 3);
        long saving = createAccount("Cards Savings " + System.nanoTime(), "private", "savings", "");

        assertThat(get("/accounts/" + fund).body()).contains("<section id=\"account-investment\" class=\"card\"").doesNotContain("id=\"account-debt\"");
        assertThat(get("/accounts/" + loan).body()).contains("<section id=\"account-debt\" class=\"card\"").doesNotContain("id=\"account-investment\"");
        String savings = get("/accounts/" + saving).body();
        assertThat(savings).contains("<section id=\"account-goals\" class=\"card\"").doesNotContain("id=\"account-debt\"")
                .doesNotContain("id=\"account-investment\"");
    }

    // ----- a scope change that leaves choices of the old scope is refused (issues #358, #531)

    private long categoryId(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    /** Puts {@code count} hand-categorised rows (Groceries, a private category) on the account, one per day, and returns the first one's id. */
    private long chooseGroceries(long account, int count, String prefix) {
        long first = 0;
        for (int i = 0; i < count; i++) {
            transactions.deliver(account, finances.accounts.Source.CSV, java.util.List.of(new finances.accounts.DeliveredTransaction(
                    LocalDate.of(2026, 10, 1).plusDays(i), null, -1234, "EUR", "Corner Grocery", "NL10SHOP0000000101", "Weekly shop",
                    finances.accounts.TransactionStatus.BOOKED, prefix + i, "raw")));
            long id = jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(account, prefix + i).query(Long.class).single();
            categories.setHand(id, categoryId("Groceries"));
            if (i == 0) {
                first = id;
            }
        }
        return first;
    }

    private String scopeOf(long account) {
        return jdbc.sql("select scope from account where id = ?").param(account).query(String.class).single();
    }

    @Test
    void aScopeChangeWithHandChoicesOfTheOldScopeIsRefusedThroughTheFormAndThroughADirectPostAndListsTheBlockingRows() throws Exception {
        long id = createAccount("Warn Current", "private", "current", "");
        long first = chooseGroceries(id, 21, "W");
        Map<String, String> change = Map.of("name", "Warn Current", "scope", "business", "kind", "current", "iban", "");

        HttpResponse<String> refused = post("/accounts/" + id, change);

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The scope was not changed").contains("21 transactions").contains("Corner Grocery")
                .contains("Groceries").contains("href=\"/transactions/").contains("and 1 more").contains("Nothing was saved")
                .doesNotContain("confirmScope").doesNotContain("anyway").doesNotContain("12.34");
        String list = refused.body().substring(refused.body().indexOf("scope-block-title"));
        assertThat(list.split("<li>", -1).length - 1).isEqualTo(20);
        assertThat(scopeOf(id)).isEqualTo("private");

        for (String confirm : new String[] {"business", "private", "anything"}) {
            HttpResponse<String> direct = post("/accounts/" + id, Map.of("name", "Warn Current", "scope", "business", "kind", "current", "iban", "",
                    "confirmScope", confirm));
            assertThat(direct.statusCode()).isEqualTo(400);
            assertThat(scopeOf(id)).isEqualTo("private");
        }
        assertThat(categories.assignment(first).categoryName()).isEqualTo("Groceries"); // what the owner chose is kept
    }

    @Test
    void theSameScopeChangeSavesAfterTheChoicesAreRemoved() throws Exception {
        long id = createAccount("Free Current", "private", "current", "");
        long first = chooseGroceries(id, 2, "F");
        Map<String, String> change = Map.of("name", "Free Current", "scope", "business", "kind", "current", "iban", "");
        assertThat(post("/accounts/" + id, change).statusCode()).isEqualTo(400);

        jdbc.sql("select id from transactions where account_id = ?").param(id).query(Long.class).list().forEach(categories::removeHand);

        assertThat(post("/accounts/" + id, change).statusCode()).isEqualTo(302);
        assertThat(scopeOf(id)).isEqualTo("business");
        assertThat(categories.assignment(first).categoryName()).isNotEqualTo("Groceries");
    }

    @Test
    void aSaveThatDoesNotChangeTheScopeIsNeverBlockedAndTheOtherFieldsAreStillChecked() throws Exception {
        long id = createAccount("Quiet Current", "private", "current", "");
        chooseGroceries(id, 1, "Q");

        assertThat(post("/accounts/" + id, Map.of("name", "Quiet Renamed", "scope", "private", "kind", "current", "iban", "")).statusCode()).isEqualTo(302);

        HttpResponse<String> refused = post("/accounts/" + id, Map.of("name", "Quiet Renamed", "scope", "private", "kind", "current", "iban", "NL00 BAD"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).doesNotContain("The scope was not changed");
    }

    @Test
    void theRefusalListsASplitRowAndNeitherTheRefusalNorALaterChangeTouchesTheRowsOrTheirRuleState() throws Exception {
        long id = createAccount("Split Current", "private", "current", "");
        long row = chooseGroceries(id, 1, "S");
        categories.setSplit(row, java.util.List.of(new finances.categories.SplitParts.Row(String.valueOf(categoryId("Groceries")), "5.00", ""),
                new finances.categories.SplitParts.Row(String.valueOf(categoryId("Shopping")), "", "")));
        String checked = "select count(*) from transactions where account_id = ? and rules_checked = 1";
        String parts = "select group_concat(position || ':' || amount_cents || ':' || category_id) from transaction_split_part where transaction_id = ?";
        long checkedBefore = jdbc.sql(checked).param(id).query(Long.class).single();
        String partsBefore = jdbc.sql(parts).param(row).query(String.class).single();
        Map<String, String> change = Map.of("name", "Split Current", "scope", "business", "kind", "current", "iban", "");

        HttpResponse<String> refused = post("/accounts/" + id, change);

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("Groceries, Shopping").contains("(split)").contains("1 transaction of this account has");
        assertThat(jdbc.sql(checked).param(id).query(Long.class).single()).isEqualTo(checkedBefore);
        assertThat(scopeOf(id)).isEqualTo("private");
        assertThat(jdbc.sql(parts).param(row).query(String.class).single()).isEqualTo(partsBefore);
    }

    // ----- rules that a scope change would leave in contradiction (issue #359)

    private long ruleOn(long account, String counterparty) {
        return categories.addRule(new finances.categories.CategoryService.RuleInput(counterparty, null, null, account, null, null, categoryId("Groceries"))).id();
    }

    private String ruleRow(long rule) {
        return jdbc.sql("select id || '|' || position || '|' || coalesce(account_id, '') || '|' || coalesce(scope, '') || '|' || category_id || '|' || coalesce(counterparty, '') from category_rule where id = ?")
                .param(rule).query(String.class).single();
    }

    @Test
    void aScopeChangeThatOnlyLeavesARuleInContradictionWarnsWithTheRuleAndSavesOnlyWhenConfirmedWithoutChangingTheRule() throws Exception {
        long id = createAccount("Rule Warn Current", "private", "current", "");
        long rule = ruleOn(id, "rulewarn shop");
        String before = ruleRow(rule);
        Map<String, String> change = Map.of("name", "Rule Warn Current", "scope", "business", "kind", "current", "iban", "");

        HttpResponse<String> warned = post("/accounts/" + id, change);

        assertThat(warned.statusCode()).isEqualTo(200);
        assertThat(warned.body()).contains("Some rules would never match").contains("sets Groceries").contains("href=\"/rules/" + rule + "/edit\"")
                .contains("name=\"confirmScope\" value=\"business\"").doesNotContain("Some rows have a category of the old scope").doesNotContain("rulewarn");
        assertThat(scopeOf(id)).isEqualTo("private");

        assertThat(post("/accounts/" + id, Map.of("name", "Rule Warn Current", "scope", "business", "kind", "current", "iban", "", "confirmScope", "business"))
                .statusCode()).isEqualTo(302);
        assertThat(scopeOf(id)).isEqualTo("business");
        assertThat(ruleRow(rule)).isEqualTo(before);
    }

    @Test
    void aScopeChangeWithRowsAndRulesIsRefusedForTheRowsFirstAndASaveWithoutAScopeChangeNeverWarnsEvenWithAFlaggedRule() throws Exception {
        long id = createAccount("Both Current", "private", "current", "");
        chooseGroceries(id, 1, "B");
        long rule = ruleOn(id, "both shop");

        HttpResponse<String> refused = post("/accounts/" + id, Map.of("name", "Both Current", "scope", "business", "kind", "current", "iban", ""));

        assertThat(refused.statusCode()).isEqualTo(400); // the owner is not asked to confirm a change that is then refused (issue #531)
        assertThat(refused.body()).contains("The scope was not changed").doesNotContain("Some rules would never match").doesNotContain("confirmScope");
        assertThat(post("/accounts/" + id, Map.of("name", "Both Current", "scope", "business", "kind", "current", "iban", "", "confirmScope", "business"))
                .statusCode()).isEqualTo(400);
        assertThat(scopeOf(id)).isEqualTo("private");
        assertThat(post("/accounts/" + id, Map.of("name", "Both Renamed", "scope", "private", "kind", "current", "iban", "")).statusCode()).isEqualTo(302);
        assertThat(ruleRow(rule)).isNotEmpty();
    }

    @Test
    void aScopeChangeWithNoRowsAndNoContradictingRulesSavesAtOnce() throws Exception {
        long id = createAccount("No Rule Current", "private", "current", "");
        long other = createAccount("Other Rule Current", "private", "current", "");
        ruleOn(other, "norule shop");

        assertThat(post("/accounts/" + id, Map.of("name", "No Rule Current", "scope", "business", "kind", "current", "iban", "")).statusCode()).isEqualTo(302);
        assertThat(scopeOf(id)).isEqualTo("business");
    }

    // ----- a way out of a refused scope change (issue #503)

    private long rowsOf(long account) {
        return jdbc.sql("select count(*) from transaction_category tc join transactions t on t.id = tc.transaction_id where t.account_id = ?").param(account)
                .query(Long.class).single();
    }

    @Test
    void theEditPageOfAnAccountHasNoSourceChoiceAndTheNewPageHasIt() throws Exception {
        long id = createAccount("Source Check", "private", "current", "");

        assertThat(get("/accounts/" + id + "/edit").body()).doesNotContain("name=\"source\"");
        assertThat(get("/accounts/new").body()).contains("name=\"source\"").containsOnlyOnce("id=\"source\"");
    }

    @Test
    void theRefusalOffersClearTheseChoicesAConfirmationNamesTheCountsAndConfirmingClearsExactlyThoseAndTheChangeThenSaves() throws Exception {
        long id = createAccount("Clear Current", "private", "current", "");
        chooseGroceries(id, 3, "CL");
        long other = createAccount("Clear Other", "private", "current", "");
        chooseGroceries(other, 1, "CO");
        Map<String, String> change = Map.of("name", "Clear Current", "scope", "business", "kind", "current", "iban", "");

        HttpResponse<String> refused = post("/accounts/" + id, change);

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("3 transactions").contains("href=\"/accounts/" + id + "/clear-choices?scope=business\"").contains("Clear these choices");
        HttpResponse<String> ask = get("/accounts/" + id + "/clear-choices?scope=business");
        assertThat(ask.statusCode()).isEqualTo(200);
        assertThat(ask.body()).contains("This removes 3 hand choices and no splits").contains("action=\"/accounts/" + id + "/clear-choices\"")
                .contains("name=\"scope\" value=\"business\"").contains("name=\"choices\" value=\"3\"").contains("class=\"destructive\"").doesNotContain("onclick=");
        assertThat(rowsOf(id)).as("a GET writes nothing").isEqualTo(3);
        HttpResponse<String> changed = post("/accounts/" + id + "/clear-choices", Map.of("scope", "business", "choices", "2", "splits", "0"));
        assertThat(changed.statusCode()).isEqualTo(302);
        assertThat(changed.headers().firstValue("Location").orElseThrow()).endsWith("/accounts/" + id + "/clear-choices?scope=business");
        assertThat(rowsOf(id)).as("numbers that differ from the confirmed ones clear nothing").isEqualTo(3);

        HttpResponse<String> cleared = post("/accounts/" + id + "/clear-choices", Map.of("scope", "business", "choices", "3", "splits", "0"));

        assertThat(cleared.statusCode()).isEqualTo(302);
        String back = cleared.headers().firstValue("Location").orElseThrow();
        assertThat(back).contains("/accounts/" + id + "/edit?scope=business&cleared=3&kept=0");
        assertThat(rowsOf(id)).isZero();
        assertThat(rowsOf(other)).as("no other account is touched").isEqualTo(1);
        assertThat(scopeOf(id)).isEqualTo("private");
        String form = get(back.substring(back.indexOf("/accounts/"))).body();
        assertThat(form).contains("3 choices were cleared. You can save the scope change now.").containsPattern("value=\"business\"[^>]*checked");
        assertThat(post("/accounts/" + id, change).statusCode()).isEqualTo(302);
        assertThat(scopeOf(id)).isEqualTo("business");
    }

    @Test
    void clearingSaysWhenThereIsNothingToClearAndRefusesAScopeItDoesNotKnow() throws Exception {
        long id = createAccount("Nothing Current", "private", "current", "");

        HttpResponse<String> ask = get("/accounts/" + id + "/clear-choices?scope=business");

        assertThat(ask.statusCode()).isEqualTo(302);
        assertThat(ask.headers().firstValue("Location").orElseThrow()).endsWith("/accounts/" + id + "/edit?scope=business");
        assertThat(get("/accounts/" + id + "/clear-choices?scope=nonsense").statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + id + "/clear-choices", Map.of("scope", "nonsense", "choices", "0", "splits", "0")).statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + id + "/clear-choices", Map.of("scope", "business")).statusCode()).as("no confirmed counts").isEqualTo(400);
        assertThat(post("/accounts/" + id + "/clear-choices", Map.of("scope", "business", "choices", "0", "splits", "0")).headers().firstValue("Location").orElseThrow())
                .contains("cleared=0");
        assertThat(get("/accounts/99999999/clear-choices?scope=business").statusCode()).isEqualTo(404);
        assertThat(get("/accounts/" + id + "/edit?cleared=abc&scope=nonsense").statusCode()).isEqualTo(200);
    }

    @Test
    void aRowTheNewScopeUnflagsAsATransferIsRefusedBeforeTheRulesWarningSoNobodyConfirmsAChangeThatIsThenRefused() throws Exception {
        long current = createAccount("Pair Current", "private", "current", "NL11XMPL0000000071");
        long savings = createAccount("Pair Savings", "private", "savings", "NL11XMPL0000000072");
        transactions.deliver(current, finances.accounts.Source.CSV, java.util.List.of(new finances.accounts.DeliveredTransaction(LocalDate.of(2026, 10, 3), null,
                -10000, "EUR", "Sam Voorbeeld", "NL11XMPL0000000072", "move", finances.accounts.TransactionStatus.BOOKED, "PAIR-1", "raw")));
        transactions.deliver(savings, finances.accounts.Source.CSV, java.util.List.of(new finances.accounts.DeliveredTransaction(LocalDate.of(2026, 10, 3), null,
                10000, "EUR", "Sam Voorbeeld", "NL11XMPL0000000071", "move", finances.accounts.TransactionStatus.BOOKED, "PAIR-2", "raw")));
        long out = jdbc.sql("select id from transactions where reference = 'PAIR-1'").query(Long.class).single();
        categories.setHand(out, categoryId("Groceries")); // private choice, made while the row is not yet a transfer
        transfers.recognise();
        for (long account : new long[] {savings, current}) {
            String name = account == savings ? "Pair Savings" : "Pair Current";
            String kind = account == savings ? "savings" : "current";
            String iban = account == savings ? "NL11XMPL0000000072" : "NL11XMPL0000000071";
            assertThat(post("/accounts/" + account, Map.of("name", name, "scope", "business", "kind", kind, "iban", iban,
                    "confirmScope", "business")).statusCode()).isEqualTo(302);
        }
        // A rule with a business category on the business account: the move back to private would contradict it, so the rules warning would come first.
        categories.addRule(new finances.categories.CategoryService.RuleInput("pair shop", null, null, savings, null, null, categoryId("Business costs")));

        HttpResponse<String> refused = post("/accounts/" + savings, Map.of("name", "Pair Savings", "scope", "private", "kind", "savings", "iban",
                "NL11XMPL0000000072"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The scope was not changed").contains("href=\"/transactions/" + out + "\"").doesNotContain("Some rules would never match")
                .doesNotContain("confirmScope");
        assertThat(scopeOf(savings)).isEqualTo("business");
    }
}
