package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.DeliveredTransaction;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The payments of a debt linked to transactions, through the real application on a temporary data folder (issue #287). The figures
 * against the hand calculation are in {@code DebtViewsTest}; this is the journey of the owner: suggested, confirmed, dismissed, removed,
 * refused, and what a page read stores. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DebtLinksPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String LOAN_IBAN = "NL67XMPL0000000004";

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-debt-links");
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
    JdbcClient jdbc;

    private int references;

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

    private long createAccount(String name, String scope, String kind, String iban) throws Exception {
        HttpResponse<String> response = post("/accounts", Map.of("name", name, "scope", scope, "kind", kind, "iban", iban));
        assertThat(response.statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("/accounts/(\\d+)$").matcher(response.headers().firstValue("Location").orElseThrow());
        assertThat(id.find()).isTrue();
        return Long.parseLong(id.group(1));
    }

    private static String days(int ago) {
        return LocalDate.now().minusDays(ago).toString();
    }

    /** A loan with a fresh balance entered {@code balanceDaysAgo} days ago, 6.000% and 200.00 a month since 400 days ago. The IBAN is made up per call. */
    private long loan(int balanceDaysAgo, String iban) throws Exception {
        long loan = createAccount("Debt Loan " + System.nanoTime(), "private", "debt", iban);
        post("/accounts/" + loan + "/balances", Map.of("amount", "10.000,00", "date", days(balanceDaysAgo)));
        assertThat(post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(400), "rate", "6", "payment", "200,00")).statusCode())
                .isEqualTo(302);
        return loan;
    }

    private long payOn(long account, int daysAgo, long cents, String iban) {
        String reference = "dl-" + System.nanoTime() + "-" + ++references;
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(LocalDate.now().minusDays(daysAgo), null, -cents, "EUR", "Example Bank",
                iban, "Fictional loan", TransactionStatus.BOOKED, reference, "raw")));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long current() throws Exception {
        return createAccount("Pay from " + System.nanoTime(), "private", "current", "");
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private static int staleMarks(String page) {
        return page.split("class=\"stale\"", -1).length - 1;
    }

    @Test
    void aSuggestedPaymentIsConfirmedAndThenCountsAndCanBeRemoved() throws Exception {
        String iban = "NL91XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        long row = payOn(current(), 10, 20_000, iban);

        String before = get("/accounts/" + loan).body();
        assertThat(before).contains("Suggested payments").contains("id=\"debt-proposals\"").contains("€200.00")
                .doesNotContain("Calculated for today").doesNotContain("Linked payments (");

        HttpResponse<String> confirmed = post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(row)));
        assertThat(confirmed.statusCode()).isEqualTo(302);
        String after = get("/accounts/" + loan).body();
        assertThat(after).contains("Calculated for today").contains("Linked payments (1)").doesNotContain("id=\"debt-proposals\"")
                .contains("follow the payments you linked");
        assertThat(count("debt_link")).isGreaterThanOrEqualTo(1);

        assertThat(post("/accounts/" + loan + "/debt-links/" + row + "/remove", Map.of()).statusCode()).isEqualTo(302);
        String removed = get("/accounts/" + loan).body();
        assertThat(removed).doesNotContain("Calculated for today").contains("id=\"debt-proposals\"").contains("They are not read from payments");
    }

    @Test
    void aDismissedPaymentIsNotSuggestedAgainAndAnotherDebtsLinkIsNotFound() throws Exception {
        String iban = "NL92XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        long other = loan(70, "");
        long row = payOn(current(), 10, 20_000, iban);

        assertThat(post("/accounts/" + loan + "/debt-links/" + row + "/reject", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/accounts/" + loan).body()).doesNotContain("id=\"debt-proposals\"");

        long freshRow = payOn(current(), 3, 20_000, iban);
        assertThat(post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(freshRow))).statusCode()).isEqualTo(302);
        assertThat(post("/accounts/" + other + "/debt-links/" + freshRow + "/remove", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/accounts/" + loan + "/debt-links", Map.of("transaction", "987654321")).statusCode()).isEqualTo(404);
        assertThat(post("/accounts/987654321/debt-links", Map.of("transaction", "1")).statusCode()).isEqualTo(404);
    }

    @Test
    void aDismissedPaymentIsListedFoldedAndAskingAgainSuggestsItAgain() throws Exception {
        String iban = "NL95XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        long other = loan(70, "");
        long row = payOn(current(), 10, 20_000, iban);
        assertThat(get("/accounts/" + loan).body()).doesNotContain("id=\"debt-dismissed\"");

        assertThat(post("/accounts/" + loan + "/debt-links/" + row + "/reject", Map.of()).statusCode()).isEqualTo(302);
        String dismissed = get("/accounts/" + loan).body();
        assertThat(dismissed).contains("id=\"debt-dismissed\"").contains("Dismissed suggestions (1)").contains("Ask again")
                .contains("/accounts/" + loan + "/debt-links/" + row + "/ask-again").doesNotContain("id=\"debt-proposals\"");

        assertThat(post("/accounts/" + other + "/debt-links/" + row + "/ask-again", Map.of()).statusCode()).isEqualTo(404);
        long rejections = count("debt_link_rejection");
        assertThat(get("/accounts/" + loan).statusCode()).isEqualTo(200);
        assertThat(count("debt_link_rejection")).as("a page read stores nothing").isEqualTo(rejections);

        assertThat(post("/accounts/" + loan + "/debt-links/" + row + "/ask-again", Map.of()).statusCode()).isEqualTo(302);
        String again = get("/accounts/" + loan).body();
        assertThat(again).contains("id=\"debt-proposals\"").doesNotContain("id=\"debt-dismissed\"");
        assertThat(post("/accounts/" + loan + "/debt-links/" + row + "/ask-again", Map.of()).statusCode()).as("nothing left to take back").isEqualTo(404);
    }

    @Test
    void aRowThatNoLongerFitsIsRefusedNextToTheSuggestionsAndNothingIsStored() throws Exception {
        String iban = "NL93XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        long tooBig = payOn(current(), 10, 90_000, iban);
        long links = count("debt_link");

        HttpResponse<String> refused = post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(tooBig)));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("is no longer suggested for this debt");
        assertThat(count("debt_link")).isEqualTo(links);
    }

    @Test
    void aPageReadStoresNothing() throws Exception {
        String iban = "NL94XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        payOn(current(), 10, 20_000, iban);
        long links = count("debt_link");
        long rejections = count("debt_link_rejection");
        long lenders = count("debt_lender");

        assertThat(get("/accounts/" + loan).statusCode()).isEqualTo(200);
        assertThat(get("/wealth").statusCode()).isEqualTo(200);

        assertThat(count("debt_link")).isEqualTo(links);
        assertThat(count("debt_link_rejection")).isEqualTo(rejections);
        assertThat(count("debt_lender")).isEqualTo(lenders);
    }

    @Test
    void theLenderIsSavedShownBackAndRefusedWithItsReasonNextToItsForm() throws Exception {
        long loan = loan(70, "");

        // The lender form is on Settings of this account; the overview keeps the line and the anchor (issue #755).
        assertThat(get("/accounts/" + loan).body()).contains("id=\"lender\"").contains("No lender entered.").doesNotContain("Name of the lender");
        assertThat(get("/accounts/" + loan + "/setup").body()).contains("id=\"lender\"").contains("Name of the lender");
        HttpResponse<String> saved = post("/accounts/" + loan + "/lender", Map.of("name", "Example Bank", "iban", "nl53 shop 0000 0001 03"));
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/accounts/" + loan + "/setup#lender");
        assertThat(get("/accounts/" + loan + "/setup").body()).contains("value=\"Example Bank\"").contains("value=\"NL53SHOP0000000103\"");
        assertThat(get("/accounts/" + loan).body()).contains("Lender: Example Bank");

        HttpResponse<String> refused = post("/accounts/" + loan + "/lender", Map.of("name", "Example Bank", "iban", "not an iban"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("This is not an IBAN").contains("value=\"not an iban\"");

        assertThat(post("/accounts/" + loan + "/lender", Map.of("name", "", "iban", "")).statusCode()).isEqualTo(302);
        assertThat(get("/accounts/" + loan + "/setup").body()).doesNotContain("value=\"Example Bank\"");
    }

    @Test
    void aLenderCannotBeSetOnAnAccountThatIsNotADebt() throws Exception {
        long saving = createAccount("Not a debt " + System.nanoTime(), "private", "savings", "");

        assertThat(post("/accounts/" + saving + "/lender", Map.of("name", "Example Bank", "iban", "")).statusCode()).isEqualTo(400);
        assertThat(get("/accounts/" + saving).body()).doesNotContain("Suggested payments").doesNotContain("id=\"lender\"");
    }

    @Test
    void theCalculatedLineCarriesTheStaleMarkOfAnOldLendersBalanceAndTheAssumedMonthsAreNamed() throws Exception {
        String iban = "NL95XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long old = loan(150, iban); // the limit of a debt is 100 days
        long fresh = loan(70, "");
        long oldRow = payOn(current(), 100, 20_000, iban);
        assertThat(post("/accounts/" + old + "/debt-links", Map.of("transaction", Long.toString(oldRow))).statusCode()).isEqualTo(302);

        String stale = get("/accounts/" + old).body();
        assertThat(stale).contains("Calculated for today");
        int marksBefore = staleMarks(stale);
        String line = stale.substring(stale.lastIndexOf("<p", stale.indexOf("Calculated for today")), stale.indexOf("Calculated for today"));
        assertThat(line).as("the calculated line has the stale mark of its own").contains("class=\"stale\"");
        assertThat(marksBefore).isGreaterThanOrEqualTo(4);
        assertThat(get("/accounts/" + fresh).body()).doesNotContain("Calculated for today");
    }

    @Test
    void theDebtSectionHasNoInlineScriptAndEveryButtonNamesItsRow() throws Exception {
        String iban = "NL96XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        payOn(current(), 10, 20_000, iban);
        String page = get("/accounts/" + loan).body();
        String section = page.substring(page.indexOf("id=\"account-debt\""), page.indexOf("</section>", page.indexOf("id=\"account-debt\"")));

        assertThat(section).doesNotContain("<script").doesNotContain(" onclick=").contains("aria-label=\"Confirm the payment of")
                .contains("aria-label=\"This payment of");
    }

    @Test
    void theWealthPageNotesThatInterestFollowsLinkedPaymentsOnceOneIsLinked() throws Exception {
        String iban = "NL97XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = loan(70, iban);
        long row = payOn(current(), 10, 20_000, iban);

        post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(row)));
        assertThat(get("/wealth").body()).contains("follow the payments you linked to transactions").doesNotContain("They are not read from payments");
    }

    @Test
    void theWealthPageNamesTheAssumedMonthsOfADebtInItsDetails() throws Exception {
        String iban = "NL98XMPL" + String.format("%010d", System.nanoTime() % 10_000_000_000L);
        long loan = createAccount("Assumed Loan " + System.nanoTime(), "private", "debt", iban);
        post("/accounts/" + loan + "/balances", Map.of("amount", "10.000,00", "date", days(100)));
        post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(400), "rate", "6", "payment", "200,00"));
        long row = payOn(current(), 75, 20_000, iban); // 75 days is more than two months back: the month before this one has no link
        assertThat(get("/wealth").body()).doesNotContain("wealth-debts-assumed");

        post("/accounts/" + loan + "/debt-links", Map.of("transaction", Long.toString(row)));

        String wealth = get("/wealth").body();
        String details = wealth.substring(wealth.indexOf("wealth-debts-details\""));
        assertThat(details).contains("wealth-debts-assumed").contains("No payment linked for ")
                .contains(finances.testing.ShownDates.month(java.time.YearMonth.now().minusMonths(1)));
        assertThat(get("/accounts/" + loan).body()).contains(finances.testing.ShownDates.month(java.time.YearMonth.now().minusMonths(1)));
    }
}
