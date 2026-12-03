package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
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

/** The history clean-up page (issue #311), through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HistoryCleanupPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final LocalDate OLD = LocalDate.of(2026, 9, 10);

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-history");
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
    CategoryService categories;

    @Autowired
    JdbcClient jdbc;

    private long account;

    @BeforeEach
    void empty() {
        for (String table : List.of("transaction_split_part", "transaction_split", "transaction_category", "transaction_review_skip", "transaction_note",
                "transactions", "category_rule")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        account = accounts.addManual("History Account", Scope.PRIVATE, Kind.CURRENT, "").id();
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static DeliveredTransaction row(LocalDate day, long cents, String counterparty, String reference) {
        return new DeliveredTransaction(day, null, cents, "EUR", counterparty, "NL10SHOP0000000101", "Description", TransactionStatus.BOOKED, reference, "raw");
    }

    private void deliver(DeliveredTransaction... rows) {
        transactions.deliver(account, Source.CSV, List.of(rows));
    }

    private long categoryByName(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private Map<String, String> group(String key, String category) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("scope", "private");
        form.put("counterparty", key);
        form.put("sort", "count");
        form.put("page", "0");
        if (category != null) {
            form.put("category", category);
        }
        return form;
    }

    @Test
    void thePageListsTheGroupsWithCountSumAndDatesAndTheProgressLineFirst() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(LocalDate.of(2026, 8, 1), -1234, "Corner Grocery", "G2"), row(OLD, -10000, "Example Energy", "E1"),
                row(LocalDate.of(2026, 10, 2), -500, "Corner Grocery", "NEW"));

        HttpResponse<String> response = get("/history-cleanup");
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("History clean-up").contains("0 of 3 old rows categorised").contains("Corner Grocery").contains("2 rows")
                .contains("2026-08-01 to 2026-09-10").contains("Example Energy").contains("1 row").contains("Leave these uncategorised")
                .contains("href=\"/history-cleanup?sort=amount&amp;page=0\"").contains("aria-current=\"true\"").contains("Back to the review inbox")
;
        assertThat(page).doesNotContain("<script>").doesNotContain("onclick=");
        assertThat(page.indexOf("Corner Grocery")).isLessThan(page.indexOf("Example Energy"));
        assertThat(page).containsPattern("aria-current=\"page\">Settings</a>");
        String byAmount = get("/history-cleanup?sort=amount").body();
        assertThat(byAmount.indexOf("Example Energy")).isLessThan(byAmount.indexOf("Corner Grocery"));
        assertThat(get("/history-cleanup?sort=nonsense&page=abc").statusCode()).isEqualTo(200);
    }

    @Test
    void withoutOldRowsThePageSaysSoAndShowsNoProgressLine() throws Exception {
        deliver(row(LocalDate.of(2026, 10, 2), -500, "Corner Grocery", "NEW"));

        String page = get("/history-cleanup").body();

        assertThat(page).contains("No old rows are waiting").doesNotContain("old rows categorised");
    }

    @Test
    void settingACategoryOnAGroupRedirectsWithTheCountAndOffersTheRule() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"), row(OLD, -300, "Example Gym", "X1"));
        long groceries = categoryByName("Groceries");

        HttpResponse<String> response = post("/history-cleanup/category", group("corner grocery", String.valueOf(groceries)));

        assertThat(response.statusCode()).isEqualTo(302);
        String location = response.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("/history-cleanup?sort=count&page=0&set=2&offer=");
        String page = get(location.substring(location.indexOf("/history-cleanup"))).body();
        assertThat(page).contains("2 transactions were given their category").contains("Remember this as a rule?").contains("2 of 3 old rows categorised")
                .contains("action=\"/history-cleanup/rule?sort=count\"");
        assertThat(page.substring(page.indexOf("class=\"list history-groups\""))).contains("Example Gym").doesNotContain("Corner Grocery");
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isZero();
    }

    @Test
    void aRefusedCategoryShowsTheErrorAndStoresNothing() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"));
        long business = categoryByName("Business costs");

        HttpResponse<String> wrongScope = post("/history-cleanup/category", group("corner grocery", String.valueOf(business)));
        HttpResponse<String> notANumber = post("/history-cleanup/category", group("corner grocery", "nope"));

        assertThat(wrongScope.statusCode()).isEqualTo(200);
        assertThat(wrongScope.body()).contains("role=\"alert\"").contains("Corner Grocery");
        assertThat(notANumber.statusCode()).isEqualTo(200);
        assertThat(notANumber.body()).contains("role=\"alert\"");
        assertThat(post("/history-cleanup/category", group("", String.valueOf(categoryByName("Groceries")))).statusCode()).isEqualTo(404);
        Map<String, String> badScope = group("corner grocery", String.valueOf(categoryByName("Groceries")));
        badScope.put("scope", "nonsense");
        assertThat(post("/history-cleanup/category", badScope).statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void aGroupAlreadyDealtWithSaysSo() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"));
        String groceries = String.valueOf(categoryByName("Groceries"));
        post("/history-cleanup/category", group("corner grocery", groceries));

        HttpResponse<String> again = post("/history-cleanup/category", group("corner grocery", groceries));

        assertThat(again.statusCode()).isEqualTo(302);
        assertThat(again.headers().firstValue("Location").orElseThrow()).contains("set=0");
        assertThat(get("/history-cleanup?set=0").body()).contains("already dealt with");
    }

    @Test
    void savingTheOfferedRuleCategorisesTheRestAndCountAgainStoresNothing() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(LocalDate.of(2026, 10, 5), -100, "Corner Grocery", "NEW"));
        String groceries = String.valueOf(categoryByName("Groceries"));
        post("/history-cleanup/category", group("corner grocery", groceries));
        long source = jdbc.sql("select transaction_id from transaction_category").query(Long.class).single();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("source", String.valueOf(source));
        form.put("counterparty", "corner grocery");
        form.put("category", groceries);
        form.put("sort", "count");

        form.put("action", "check");
        HttpResponse<String> check = post("/history-cleanup/rule?sort=amount", form);
        assertThat(check.statusCode()).isEqualTo(200);
        assertThat(check.body()).contains("It would also catch 1 other transaction");
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isZero();

        form.put("action", "save");
        HttpResponse<String> save = post("/history-cleanup/rule", form);
        assertThat(save.statusCode()).isEqualTo(302);
        assertThat(save.headers().firstValue("Location").orElseThrow()).contains("/history-cleanup?sort=count&page=0&caught=1");
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void leavingAGroupUncategorisedTakesItOffTheListAndShowsTheProgress() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"), row(OLD, -300, "Example Gym", "X1"));

        HttpResponse<String> response = post("/history-cleanup/leave", group("corner grocery", null));

        assertThat(response.statusCode()).isEqualTo(302);
        String location = response.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("left=2");
        String page = get(location.substring(location.indexOf("/history-cleanup"))).body();
        assertThat(page).contains("2 rows were left uncategorised").contains("0 of 3 old rows categorised").contains("2 left uncategorised");
        assertThat(page.substring(page.indexOf("class=\"list history-groups\""))).contains("Example Gym").doesNotContain("Corner Grocery");
        assertThat(get("/review").body()).contains("1 older row is not categorised");
    }

    @Test
    void theProgressSaysHowManyAreCategorisedAndHowManyWereLeft() throws Exception {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(row(OLD, -100, "Counterparty " + i, "R" + i));
        }
        deliver(rows.toArray(new DeliveredTransaction[0]));
        String groceries = String.valueOf(categoryByName("Groceries"));
        for (int i = 1; i <= 4; i++) {
            post("/history-cleanup/category", group("counterparty " + i, groceries));
        }
        post("/history-cleanup/leave", group("counterparty 5", null));

        assertThat(get("/history-cleanup").body()).contains("4 of 10 old rows categorised").contains("1 left uncategorised");
    }

    @Test
    void rowsWithoutACounterpartyGetOneLineThatLinksToTheTransactionsFilter() throws Exception {
        deliver(row(OLD, -100, "", "N1"), row(OLD, -100, "Example Gym", "X1"));

        String page = get("/history-cleanup").body();

        assertThat(page).contains("1 old row has no counterparty").contains("href=\"/transactions?to=2026-09-30&amp;category=none\"");
    }

    @Test
    void aGetNeverWrites() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"));
        long before = jdbc.sql("select (select count(*) from transaction_category) + (select count(*) from transaction_review_skip) + (select count(*) from category_rule)")
                .query(Long.class).single();

        get("/history-cleanup");
        get("/history-cleanup?offer=" + jdbc.sql("select id from transactions").query(Long.class).single() + "&caught=3&set=1&left=2");

        long after = jdbc.sql("select (select count(*) from transaction_category) + (select count(*) from transaction_review_skip) + (select count(*) from category_rule)")
                .query(Long.class).single();
        assertThat(after).isEqualTo(before);
    }
}
