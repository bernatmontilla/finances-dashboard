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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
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

        String page = get("/fixed-costs").body();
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

        Matcher rejections = Pattern.compile("<details id=\"rejections\">.*?</details>", Pattern.DOTALL).matcher(get("/fixed-costs").body());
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
        String due = LocalDate.now().plusDays(100).toString();
        assertThat(post("/reservations", reservation("Example Gym year", "2.400,00", due, "200,00")).statusCode()).isEqualTo(302);

        String row = row(get("/reservations").body(), "Example Gym year");

        inOrder(row, "row-name", "row-amount", "row-detail", "actions");
        assertThat(cell(row, "row-amount")).contains("€2,400.00").doesNotContain("Reserved");
        assertThat(cell(row, "row-detail")).contains("Reserved €200.00 of €2,400.00").contains("Due " + due).contains("per month");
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
        String due = LocalDate.now().plusDays(60).toString();
        assertThat(post("/reservations", reservation("Example Standing fee", "80,00", due, "20,00")).statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("id=\"reservation-(\\d+)\"[^>]*>\\s*<span class=\"row-name\"[^>]*>Example Standing fee")
                .matcher(get("/reservations").body());
        assertThat(id.find()).isTrue();

        String page = get("/reservations/" + id.group(1) + "/close").body();

        Matcher standing = Pattern.compile("<p class=\"reservation-due\">(.*?)</p>", Pattern.DOTALL).matcher(page);
        assertThat(standing.find()).isTrue();
        assertThat(standing.group(1)).contains("Example Standing fee").contains("Due " + due).contains("Reserved €20.00 of €80.00");
    }

    @Test
    void aFixedCostRowHasItsAmountWithTheRhythmUnderItAndTheStatusBelow() throws Exception {
        String charged = LocalDate.now().toString();
        assertThat(post("/fixed-costs", fixedCost("Example Landlord rent", "1.234,56", "monthly", charged)).statusCode()).isEqualTo(302);

        String page = get("/fixed-costs").body();
        // A running fixed cost is a row of the table of its scope (issue #313): name, amount with its rhythm, state, date, then the folded menu.
        Matcher tableRow = Pattern.compile("<tr[^>]*id=\"fixed-cost-\\d+\"[^>]*>.*?</tr>", Pattern.DOTALL).matcher(page);
        assertThat(tableRow.find()).as("a table row for the fixed cost").isTrue();
        String row = tableRow.group();

        inOrder(row, "col-name", "col-amount", "col-state", "col-date", "col-actions");
        assertThat(cell(row, "col-name")).contains("Example Landlord rent");
        assertThat(cell(row, "col-amount")).contains("€1,234.56").contains("class=\"rhythm muted\">every month<");
        assertThat(cell(row, "col-state")).contains("Still to come this month");
        assertThat(cell(row, "col-date")).contains("expected " + charged);
        assertThat(row).doesNotContain("class=\"balance\"");
        assertThat(page).contains("class=\"fixed-costs-table\"");
        String glance = row(get("/").body(), "Example Landlord rent");
        assertThat(glance).as("Today: a date tile, the name and the amount").contains("class=\"date-tile\"").contains("class=\"amount\">€1,234.56<")
                .contains("expected " + charged);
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
            String row = row(after, name);
            inOrder(row, "row-name", "row-amount", "row-detail", "actions");
            assertThat(cell(row, "row-amount")).contains("every month");
        }
        assertThat(after).contains("class=\"list fixed-costs closed rows\"");
    }

    private static String idOf(String page, String name) {
        Matcher matcher = Pattern.compile("id=\"fixed-cost-(\\d+)\"[^>]*>\\s*(?:<span class=\"row-name\"[^>]*>|<td[^>]*>\\s*<strong class=\"fc-name\"[^>]*>)" + Pattern.quote(name)).matcher(page);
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
        Matcher table = Pattern.compile("<table[^>]*class=\"transactions-table no-account\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).as("the account page's list is the table of #308 without the account column").isTrue();
        String rows = table.group();
        assertThat(rows).contains("Example Client BV").contains("Corner Grocery");
        assertThat(rows).containsOnlyOnce("<tr role=\"row\" class=\"incoming\">").containsOnlyOnce("class=\"amount incoming\"");
        assertThat(page).doesNotContain("class=\"list transactions\"");
        assertThat(rows.substring(rows.indexOf("<tbody"))).containsOnlyOnce(">pending<");
    }

    @Test
    void theAccountPagesTableHasFiveColumnsWithoutTheAccountAndAKeyboardAndScreenReaderLabel() throws Exception {
        long id = accounts.addManual("Account Table", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(today, null, -1234, "EUR", "Corner Grocery", "NL80SHOP0000000102", "Groceries",
                        TransactionStatus.BOOKED, "AT1", "raw")));

        String page = get("/accounts/" + id).body();

        Matcher table = Pattern.compile("<table[^>]*class=\"transactions-table no-account\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).isTrue();
        String html = table.group();
        assertThat(html).contains("aria-labelledby=\"account-transactions-heading\"");
        assertThat(page).contains("id=\"account-transactions-heading\"");
        assertThat(Pattern.compile("<th [^>]*scope=\"col\"").matcher(html).results().count()).isEqualTo(5);
        assertThat(html).doesNotContain(">Account<").doesNotContain("col-account");
        assertThat(html).contains("Corner Grocery").contains("-€12.34").contains("href=\"/transactions/");
        assertThat(get("/app.css").body()).contains(".transactions-table.no-account td.col-date { grid-column: 1 / -1; }");
    }

    @Test
    void theTransactionsPageIsOneTableWithSixColumnsAndOneRowPerTransaction() throws Exception {
        long id = accounts.addManual("Table Transactions", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(today.minusDays(1), null, 123456, "EUR", "Example Client BV", "NL10SHOP0000000101", "Invoice 9",
                        TransactionStatus.BOOKED, "TB1", "raw"),
                new DeliveredTransaction(today, null, -1234, "EUR", "Corner Grocery", "NL80SHOP0000000102", "Groceries",
                        TransactionStatus.PENDING, null, "raw")));

        String page = get("/transactions?account=" + id).body();

        Matcher table = Pattern.compile("<table[^>]*class=\"transactions-table\".*?</table>", Pattern.DOTALL).matcher(page);
        assertThat(table.find()).isTrue();
        String html = table.group();
        assertThat(page).contains("aria-labelledby=\"transactions-heading\"").contains("id=\"transactions-heading\"");
        assertThat(Pattern.compile("<th [^>]*scope=\"col\"").matcher(html).results().count()).isEqualTo(6);
        assertThat(html.indexOf(">Date<")).isLessThan(html.indexOf(">Counterparty<"));
        assertThat(html.indexOf(">Counterparty<")).isLessThan(html.indexOf(">Description<"));
        assertThat(html.indexOf(">Description<")).isLessThan(html.indexOf(">Category<"));
        assertThat(html.indexOf(">Category<")).isLessThan(html.indexOf(">Account<"));
        assertThat(html.indexOf(">Account<")).isLessThan(html.indexOf(">Amount<"));
        String body = html.substring(html.indexOf("<tbody"));
        assertThat(Pattern.compile("<tr[ >]").matcher(body).results().count()).as("one row per transaction").isEqualTo(2);
        assertThat(body).containsOnlyOnce("<tr role=\"row\" class=\"incoming\">").containsOnlyOnce("class=\"amount incoming\"")
                .contains("€1,234.56").contains("-€12.34").doesNotContain("+€");
        assertThat(body).as("a pending mark once").containsOnlyOnce(">pending<");
        assertThat(page).doesNotContain("class=\"list transactions\"").contains("Table Transactions").containsPattern("pending, not in the sums");
    }

    @Test
    void theStylesheetHoldsTheTableAndTheFilterPanelRules() throws Exception {
        String css = get("/app.css").body();

        assertThat(css).contains("@media (min-width: 64rem)").contains(".transactions-table td.col-who { grid-column: 1 / 3;")
                .contains("@supports selector(::details-content)");
        int supports = css.indexOf("@supports selector(::details-content)");
        int hidden = css.indexOf("details.filters > summary { display: none; }");
        assertThat(hidden).as("the summary is only hidden where ::details-content is understood").isGreaterThan(supports);
        assertThat(css.indexOf("details.filters > summary { display: none; }", hidden + 1)).isEqualTo(-1);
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
    void theFixedCostsRowGridCapsItsSecondTrackSoTheNameColumnKeepsItsWidth() throws Exception {
        String css = get("/app.css").body();

        Matcher row = Pattern.compile("\\.fixed-costs-table tr \\{([^}]*)\\}").matcher(css);
        assertThat(row.find()).isTrue();
        assertThat(row.group(1)).contains("grid-template-columns: minmax(0, 1fr) fit-content(50%)").doesNotContain("1fr) auto");
    }

    @Test
    void theFixedCostsColumnsGiveActionsRoomForAnOpenPanel() throws Exception {
        String css = get("/app.css").body();

        Map<String, Integer> width = new HashMap<>();
        Matcher widths = Pattern.compile("\\.fixed-costs-table th\\.col-(\\w+) \\{ width: (\\d+)%").matcher(css);
        while (widths.find()) {
            width.put(widths.group(1), Integer.parseInt(widths.group(2)));
        }
        assertThat(width).containsOnlyKeys("name", "amount", "state", "date", "actions");
        assertThat(width.get("actions")).isGreaterThanOrEqualTo(30).isGreaterThan(width.get("state"));
        assertThat(width.get("state")).isLessThanOrEqualTo(16);
        assertThat(width.get("amount")).isEqualTo(14);
        assertThat(width.get("date")).isEqualTo(20);
        assertThat(width.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
    }
}
