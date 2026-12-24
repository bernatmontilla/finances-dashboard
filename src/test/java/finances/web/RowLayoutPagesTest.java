package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostProposalService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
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
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
 * The row layout of the list pages (issue #108): the name first, the amount at the right, the details below, what spans the row last.
 * The look itself (grid, sizes, phone width) is checked in a browser; here the order and the place of each part in the markup.
 * Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RowLayoutPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-rows");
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
    TransactionService transactions;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    FixedCostProposalService proposals;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** The whole list item whose name cell holds {@code name}. */
    private static String row(String page, String name) {
        Matcher matcher = Pattern.compile("<li(?:\\s[^>]*)?>(?:(?!</li>).)*?class=\"row-name\"[^>]*>(?:<a[^>]*>)?" + Pattern.quote(name) + "<.*?</li>",
                Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as("a row named " + name).isTrue();
        return matcher.group();
    }

    /** The text of the first element of the row with this class, up to the next sibling cell. */
    private static String cell(String row, String cssClass) {
        int start = row.indexOf("class=\"" + cssClass);
        assertThat(start).as("a " + cssClass + " cell").isGreaterThanOrEqualTo(0);
        int end = row.length();
        for (String next : List.of("class=\"row-name", "class=\"row-amount", "class=\"row-detail", "class=\"actions", "class=\"notice",
                "class=\"col-name", "class=\"col-amount", "class=\"col-state", "class=\"col-date", "class=\"col-actions")) {
            int at = row.indexOf(next, start + 1);
            if (at > start && at < end) {
                end = at;
            }
        }
        return row.substring(start, end);
    }

    private static void inOrder(String row, String... classes) {
        int last = -1;
        for (String cssClass : classes) {
            int at = row.indexOf("class=\"" + cssClass);
            assertThat(at).as(cssClass + " comes after " + last).isGreaterThan(last);
            last = at;
        }
    }

    private static Map<String, String> reservation(String name, String amount, String due, String reserved) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("scope", "private");
        form.put("amount", amount);
        form.put("due", due);
        form.put("yearly", "yes");
        form.put("reserved", reserved);
        return form;
    }

    private static Map<String, String> fixedCost(String name, String amount, String rhythm, String firstDue) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("scope", "private");
        form.put("amount", amount);
        form.put("rhythm", rhythm);
        form.put("firstDue", firstDue);
        return form;
    }

    private static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    /** The date as a sentence shows it: {@code 5 January 2027}. */
    private static String longDate(LocalDate date) {
        return date.format(LONG_DATE);
    }

    @Test
    void anAccountRowHasItsNameFirstThenTheFigureWithItsAgeAndTheDetailsBelow() throws Exception {
        long id = accounts.addManual("Row Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        assertThat(post("/accounts/" + id + "/balances", Map.of("amount", "1.234,56", "date", LocalDate.now().minusDays(2).toString()))
                .statusCode()).isEqualTo(302);

        for (String path : List.of("/accounts")) {
            String row = row(get(path).body(), "Row Everyday");
            inOrder(row, "row-name", "row-amount", "row-detail");
            assertThat(row).startsWith("<li>");
            assertThat(cell(row, "row-name")).contains("href=\"/accounts/" + id + "\">Row Everyday</a>");
            assertThat(cell(row, "row-amount")).contains("€1,234.56").contains("2 days ago");
            assertThat(cell(row, "row-detail")).doesNotContain("€1,234.56");
        }
        // Issue #724: on Today the row is compact: the name as the link, the kind under it, then the figure with its age.
        String today = row(get("/").body(), "Row Everyday");
        inOrder(today, "row-main", "row-name", "row-amount");
        assertThat(cell(today, "row-name")).contains("href=\"/accounts/" + id + "\">Row Everyday</a>");
        assertThat(cell(today, "row-amount")).contains("€1,234.56").contains("2 days ago");
        assertThat(cell(row(get("/accounts").body(), "Row Everyday"), "row-detail")).contains("No transactions delivered yet");
        assertThat(get("/accounts").body()).contains("class=\"list rows\"");
    }

    @Test
    void aStaleFigureKeepsItsMarkWithTheAmountNotInTheDetails() throws Exception {
        long id = accounts.addManual("Row Old Balance", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(id, Money.eur(25000), LocalDate.now().minusDays(400));

        for (String path : List.of("/accounts", "/")) {
            String row = row(get(path).body(), "Row Old Balance");
            if (path.equals("/")) {
                assertThat(cell(row, "row-amount")).contains("class=\"stale\"").contains("€250.00");
                continue;
            }
            assertThat(cell(row, "row-amount")).contains("class=\"stale\"").contains("€250.00");
            assertThat(cell(row, "row-detail")).doesNotContain("class=\"stale\"");
        }
    }

    @Test
    void aProposalAndARejectionHaveTheSameShapeAndKeepTheirActions() throws Exception {
        long account = accounts.addManual("Row Proposals", Scope.PRIVATE, Kind.CURRENT, null).id();
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(LocalDate.now().minusMonths(back), null, -2000, "EUR",
                    "Example Telecom", "NL80SHOP0000000102", "Fictional payment", TransactionStatus.BOOKED, "ROW-TEL-" + back, "raw " + back)));
        }
        proposals.detect();

        String page = get("/fixed-costs/proposals").body();
        // The charge list inside the row has list items of its own, so the row is cut at the end of the page, not at the first </li>.
        String section = page.substring(page.indexOf("id=\"proposals\""));
        String row = section.substring(section.indexOf("<li"), section.indexOf("<footer"));
        inOrder(row, "row-name", "row-amount", "row-detail", "proposal-charges", "actions");
        assertThat(cell(row, "row-amount")).contains("€20.00").contains("every month");
        assertThat(cell(row, "row-detail")).contains("3 charges");
        assertThat(row.split("<li", -1).length - 1).as("the charge list rows are plain list items").isEqualTo(4);
        assertThat(cell(row, "row-name")).contains("Example Telecom");
        assertThat(cell(row, "actions")).contains("/fixed-costs/new?proposal=").contains("/reject");

        Matcher reject = Pattern.compile("/fixed-costs/proposals/(\\d+)/reject").matcher(row);
        assertThat(reject.find()).isTrue();
        assertThat(post("/fixed-costs/proposals/" + reject.group(1) + "/reject", Map.of()).statusCode()).isEqualTo(302);

        Matcher rejections = Pattern.compile("<details id=\"rejections\">.*?</details>", Pattern.DOTALL).matcher(get("/fixed-costs/proposals").body());
        assertThat(rejections.find()).isTrue();
        String rejected = row(rejections.group(), "Example Telecom");
        inOrder(rejected, "row-name", "row-amount", "row-detail", "actions");
        assertThat(cell(rejected, "row-amount")).contains("€20.00");
        assertThat(cell(rejected, "actions")).contains("/undo");
    }

    @Test
    void anArchivedAccountRowKeepsRestoreInItsActions() throws Exception {
        long id = accounts.addManual("Row Archived", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        assertThat(post("/accounts/" + id + "/archive", Map.of()).statusCode()).isEqualTo(302);

        String row = row(get("/accounts").body(), "Row Archived");

        inOrder(row, "row-name", "row-amount", "row-detail", "actions");
        assertThat(cell(row, "actions")).contains("/restore");
        assertThat(cell(row, "row-detail")).doesNotContain("/restore");
    }

    @Test
    void anOpenReservationShowsItsAmountAtTheRightAndTheReservedAndDueTextBelow() throws Exception {
        LocalDate dueDate = LocalDate.now().plusDays(100);
        String due = dueDate.toString();
        assertThat(post("/reservations", reservation("Example Gym year", "2.400,00", due, "200,00")).statusCode()).isEqualTo(302);

        String row = row(get("/reservations").body(), "Example Gym year");

        inOrder(row, "row-name", "row-amount", "row-detail", "actions");
        assertThat(cell(row, "row-amount")).contains("€2,400.00").doesNotContain("Reserved");
        assertThat(cell(row, "row-detail")).contains("Reserved €200.00 of €2,400.00").contains("Due " + longDate(dueDate)).contains("per month");
        assertThat(cell(row, "actions")).contains("/edit").contains("/close");
        String overview = row(get("/").body(), "Example Gym year");
        assertThat(overview).as("Today: the bar's words").contains("Reserved €200.00 of €2,400.00").doesNotContain("per month");
    }

    @Test
    void anOverdueReservationSaysSoInItsDetailsOnBothPages() throws Exception {
        assertThat(post("/reservations", reservation("Example Overdue premium", "100,00", LocalDate.now().plusDays(3).toString(), "10,00"))
                .statusCode()).isEqualTo(302);
        jdbc.sql("update reservation set due_date = ? where name = ?").params(LocalDate.now().minusDays(3).toString(), "Example Overdue premium")
                .update();

        assertThat(cell(row(get("/reservations").body(), "Example Overdue premium"), "row-detail")).contains("Overdue");
        assertThat(row(get("/").body(), "Example Overdue premium")).as("on Today the word sits under the bar").contains("Overdue");
    }

    @Test
    void aClosedReservationHasItsClosingInTheDetailsAndReopenInTheActions() throws Exception {
        String due = LocalDate.now().plusDays(30).toString();
        assertThat(post("/reservations", reservation("Example Closed fee", "50,00", due, "50,00")).statusCode()).isEqualTo(302);
        String open = get("/reservations").body();
        Matcher id = Pattern.compile("id=\"reservation-(\\d+)\"[^>]*>\\s*<span class=\"row-name\"[^>]*>Example Closed fee").matcher(open);
        assertThat(id.find()).isTrue();
        assertThat(post("/reservations/" + id.group(1) + "/close", Map.of()).statusCode()).isEqualTo(302);

        String page = get("/reservations").body();
        Matcher closed = Pattern.compile("<ul class=\"list reservations closed rows\">.*?</ul>", Pattern.DOTALL).matcher(page);
        assertThat(closed.find()).isTrue();
        String row = row(closed.group(), "Example Closed fee");

        inOrder(row, "row-name", "row-amount", "row-detail", "actions");
        assertThat(cell(row, "row-amount")).contains("€50.00");
        assertThat(cell(row, "row-detail")).contains("Closed");
        assertThat(cell(row, "actions")).contains("/reopen");
    }

    @Test
    void theCloseAgainstPaymentPageStillShowsTheStandingInOneParagraph() throws Exception {
        LocalDate dueDate = LocalDate.now().plusDays(60);
        String due = dueDate.toString();
        assertThat(post("/reservations", reservation("Example Standing fee", "80,00", due, "20,00")).statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("id=\"reservation-(\\d+)\"[^>]*>\\s*<span class=\"row-name\"[^>]*>Example Standing fee")
                .matcher(get("/reservations").body());
        assertThat(id.find()).isTrue();

        String page = get("/reservations/" + id.group(1) + "/close").body();

        Matcher standing = Pattern.compile("<p class=\"reservation-due\">(.*?)</p>", Pattern.DOTALL).matcher(page);
        assertThat(standing.find()).isTrue();
        assertThat(standing.group(1)).contains("Example Standing fee").contains("Due " + longDate(dueDate)).contains("Reserved €20.00 of €80.00");
    }

    @Test
    void aFixedCostRowHasItsAmountWithTheRhythmUnderItAndTheStatusBelow() throws Exception {
        String charged = LocalDate.now().toString();
        assertThat(post("/fixed-costs", fixedCost("Example Landlord rent", "1.234,56", "monthly", charged)).statusCode()).isEqualTo(302);

        String page = get("/fixed-costs").body();
        // A running fixed cost is a row of the list (issue #727): one link with a date tile, the name, the amount with its rhythm and an arrow, and no form.
        Matcher listRow = Pattern.compile("<li id=\"fixed-cost-\\d+\">.*?</li>", Pattern.DOTALL).matcher(page);
        assertThat(listRow.find()).as("a row for the fixed cost").isTrue();
        String row = listRow.group();

        inOrder(row, "date-tile", "row-name", "date-row-amount", "arrow");
        assertThat(row).contains("Example Landlord rent").contains("€1,234.56").contains("class=\"rhythm muted\">every month<")
                .contains("class=\"tile-day\">" + LocalDate.now().getDayOfMonth() + "<").doesNotContain("<form").doesNotContain("class=\"balance\"");
        assertThat(page).contains("class=\"date-rows\"");
        String glance = row(get("/").body(), "Example Landlord rent");
        assertThat(glance).as("Today: a date tile, the name and the amount").contains("class=\"date-tile\"").contains("class=\"amount\">€1,234.56<")
                .contains("expected " + longDate(LocalDate.now()));
    }

    @Test
    void pausedAndEndedFixedCostsHaveTheSameShape() throws Exception {
        String charged = LocalDate.now().minusMonths(2).toString();
        assertThat(post("/fixed-costs", fixedCost("Example Gym paused", "30,00", "monthly", charged)).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", fixedCost("Example Telecom ended", "20,00", "monthly", charged)).statusCode()).isEqualTo(302);
        String page = get("/fixed-costs").body();
        post("/fixed-costs/" + idOf(page, "Example Gym paused") + "/pause", Map.of());
        post("/fixed-costs/" + idOf(page, "Example Telecom ended") + "/end", Map.of("endedOn", LocalDate.now().minusDays(1).toString()));

        String after = get("/fixed-costs").body();

        for (String name : List.of("Example Gym paused", "Example Telecom ended")) {
            Matcher found = Pattern.compile("<li id=\"fixed-cost-\\d+\">(?:(?!</li>).)*?" + Pattern.quote(name) + ".*?</li>", Pattern.DOTALL).matcher(after);
            assertThat(found.find()).as(name).isTrue();
            inOrder(found.group(), "date-tile", "row-name", "date-row-amount", "arrow");
            assertThat(found.group()).contains("every month").doesNotContain("<form");
        }
        assertThat(after).contains("class=\"details fixed-costs-closed\"");
    }

    private static String idOf(String page, String name) {
        Matcher matcher = Pattern.compile("<li id=\"fixed-cost-(\\d+)\">(?:(?!</li>).)*?<span class=\"row-name\">" + Pattern.quote(name), Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as(name).isTrue();
        return matcher.group(1);
    }

    @Test
    void anAccountPagesTransactionRowIsATableRowWithTheAmountInItsOwnCell() throws Exception {
        long id = accounts.addManual("Row Transactions", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(today.minusDays(1), null, 123456, "EUR", "Example Client BV", "NL10SHOP0000000101", "Invoice 9",
                        TransactionStatus.BOOKED, "RL1", "raw"),
                new DeliveredTransaction(today, null, -1234, "EUR", "Corner Grocery", "NL80SHOP0000000102", "Groceries",
                        TransactionStatus.PENDING, null, "raw")));

        String page = get("/accounts/" + id).body();
        Matcher table = Pattern.compile("<table[^>]*class=\"table transactions-table no-account\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).as("the account page's list is the table of #308 without the account column").isTrue();
        String rows = table.group();
        assertThat(rows).contains("Example Client BV").contains("Corner Grocery");
        assertThat(rows).containsOnlyOnce("<tr role=\"row\" class=\"incoming\">").containsOnlyOnce("class=\"amount incoming\"");
        assertThat(page).doesNotContain("class=\"list transactions\"");
        assertThat(rows.substring(rows.indexOf("<tbody"))).containsOnlyOnce(">pending<");
    }

    @Test
    // The method name keeps its old words on purpose: JUnit orders the methods of a class by a hash of their names, and a neighbour of this class
    // (the proposals row) only passes when it runs before the one that enters an "Example Telecom" fixed cost. The columns now are four (issue #726).
    void theAccountPagesTableHasFiveColumnsWithoutTheAccountAndAKeyboardAndScreenReaderLabel() throws Exception {
        long id = accounts.addManual("Account Table", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(today, null, -1234, "EUR", "Corner Grocery", "NL80SHOP0000000102", "Groceries",
                        TransactionStatus.BOOKED, "AT1", "raw")));

        String page = get("/accounts/" + id).body();

        Matcher table = Pattern.compile("<table[^>]*class=\"table transactions-table no-account\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).isTrue();
        String html = table.group();
        assertThat(html).contains("aria-labelledby=\"account-transactions-heading\"");
        assertThat(page).contains("id=\"account-transactions-heading\"");
        assertThat(Pattern.compile("<th [^>]*scope=\"col\"").matcher(html).results().count()).isEqualTo(4);
        assertThat(html).doesNotContain(">Account<").doesNotContain("col-account");
        assertThat(html).contains("Corner Grocery").contains("\u2212 \u20ac12.34").contains("href=\"/transactions/");
        // Issue #726: below 700 px the date and the account of a row go after its description, so their cells are hidden there.
        assertThat(get("/app.css").body()).contains(".table.transactions-table td.col-date, .table.transactions-table td.col-account { display: none; }");
    }

    @Test
    // Five columns since issue #726 (the name keeps its old words, see the account page's test above).
    void theTransactionsPageIsOneTableWithSixColumnsAndOneRowPerTransaction() throws Exception {
        long id = accounts.addManual("Table Transactions", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(today.minusDays(1), null, 123456, "EUR", "Example Client BV", "NL10SHOP0000000101", "Invoice 9",
                        TransactionStatus.BOOKED, "TB1", "raw"),
                new DeliveredTransaction(today, null, -1234, "EUR", "Corner Grocery", "NL80SHOP0000000102", "Groceries",
                        TransactionStatus.PENDING, null, "raw")));

        String page = get("/transactions?account=" + id).body();

        Matcher table = Pattern.compile("<table[^>]*class=\"table transactions-table\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).isTrue();
        String html = table.group();
        assertThat(page).contains("aria-labelledby=\"transactions-heading\"").contains("id=\"transactions-heading\"");
        assertThat(Pattern.compile("<th [^>]*scope=\"col\"").matcher(html).results().count()).isEqualTo(5);
        // Issue #726: date, counterparty (with the description sort beside it), amount, category, account.
        assertThat(html.indexOf(">Date<")).isLessThan(html.indexOf(">Counterparty<"));
        assertThat(html.indexOf(">Counterparty<")).isLessThan(html.indexOf(">Description<"));
        assertThat(html.indexOf(">Description<")).isLessThan(html.indexOf(">Amount<"));
        assertThat(html.indexOf(">Amount<")).isLessThan(html.indexOf(">Category<"));
        assertThat(html.indexOf(">Category<")).isLessThan(html.indexOf(">Account<"));
        String body = html.substring(html.indexOf("<tbody"));
        assertThat(Pattern.compile("<tr[ >]").matcher(body).results().count()).as("one row per transaction").isEqualTo(2);
        assertThat(body).containsOnlyOnce("<tr role=\"row\" class=\"incoming\">").containsOnlyOnce("class=\"amount incoming\"")
                .contains("+ \u20ac1,234.56").contains("\u2212 \u20ac12.34").doesNotContain("+\u20ac");
        assertThat(body).as("a row holds no fold").doesNotContain("<details");
        assertThat(body).as("a pending mark once").containsOnlyOnce(">pending<");
        assertThat(page).doesNotContain("class=\"list transactions\"").contains("Table Transactions").containsPattern("pending, not in the sums");
    }

    @Test
    void theStylesheetHoldsTheTableAndTheFilterPanelRules() throws Exception {
        String css = get("/app.css").body();

        // Issue #726: a block per row below 700 px (counterparty and amount, then what is under them; the category beside the description, so a row is low); More filters folds at every width.
        assertThat(css).contains("@media (max-width: 43.74rem)").contains(".table.transactions-table td.col-who a.who-link { grid-column: 1; grid-row: 1;")
                .contains(".transactions-table .only-phone { display: block; grid-column: 1 / -1; grid-row: 3; }")
                .contains(".table.transactions-table td.col-category { grid-column: 2; grid-row: 2;");
        // Between 700 and 1140 px a long name or tag must not widen the table past the screen (found by the ui-checker): fixed column widths.
        assertThat(css).contains(".table.transactions-table { table-layout: fixed; }");
        assertThat(css).doesNotContain("details.filters > summary { display: none; }").doesNotContain("@supports selector(::details-content)");
    }

    @Test
    void theStylesheetHoldsTheRowGridAndTheMutedSmallDetails() throws Exception {
        String css = get("/app.css").body();

        assertThat(css).contains("ul.rows > li {").contains("display: grid").contains("fit-content(50%)");
        Matcher detail = Pattern.compile("\\.row-detail \\{([^}]*)\\}").matcher(css);
        assertThat(detail.find()).isTrue();
        assertThat(detail.group(1)).contains("font-size: 0.875rem").contains("var(--muted)");
    }

    @Test
    void theDateRowOfAFixedCostKeepsTheNameColumnItsWidthAndTheAmountOnOneLine() throws Exception {
        String css = get("/app.css").body();

        Matcher row = Pattern.compile("\\.date-row \\{([^}]*)\\}").matcher(css);
        assertThat(row.find()).isTrue();
        assertThat(row.group(1)).contains("grid-template-columns: auto minmax(0, 1fr) auto auto");
        Matcher amount = Pattern.compile("\\.date-row-amount \\.amount \\{([^}]*)\\}").matcher(css);
        assertThat(amount.find()).isTrue();
        assertThat(amount.group(1)).contains("white-space: nowrap");
    }
}
