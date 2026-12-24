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
    void aGroupWithoutHistorySaysWhatTheShopLooksLike() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "K1"));

        assertThat(get("/history-cleanup").body()).contains("This looks like a supermarket.").contains("name=\"category\" value=\"" + categoryByName("Groceries") + "\"");
    }

    @Test
    void everyGroupHasItsBoxBesideItsNameAndTheSameThreeControlsWithOrWithoutASuggestion() throws Exception {
        deliver(row(OLD.minusDays(40), -900, "Corner Grocery", "G-EARLIER"), row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -10000, "Example Landlord", "E1"));
        long earlier = jdbc.sql("select id from transactions where reference = 'G-EARLIER'").query(Long.class).single();
        categories.setHand(earlier, categoryByName("Groceries"));

        String page = get("/history-cleanup").body();

        String list = page.substring(page.indexOf("class=\"list history-groups\""), page.indexOf("id=\"several\""));
        String[] items = list.split("<li", -1);
        assertThat(items.length - 1).isEqualTo(2);
        int withSuggestion = 0;
        for (int i = 1; i < items.length; i++) {
            String item = items[i];
            if (item.contains("class=\"suggest\"")) {
                withSuggestion++;
            }
            String who = item.substring(item.indexOf("<span class=\"who\">"), item.indexOf("</strong>"));
            assertThat(who).as("the box is the first thing in .who, before the name").containsPattern("(?s)<span class=\"who\">\\s*<label class=\"group-tick\">.*<strong");
            assertThat(item).contains("class=\"pick\"").contains("class=\"skip\"").contains("class=\"several\"");
        }
        assertThat(withSuggestion).as("one group has a suggestion and one has none").isEqualTo(1);
    }

    @Test
    void thePageListsTheGroupsWithCountSumAndDatesAndTheProgressLineFirst() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(LocalDate.of(2026, 8, 1), -1234, "Corner Grocery", "G2"), row(OLD, -10000, "Example Energy", "E1"),
                row(LocalDate.of(2026, 10, 2), -500, "Corner Grocery", "NEW"));

        HttpResponse<String> response = get("/history-cleanup");
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("History clean-up").contains("0 of 3 old rows categorised").contains("Corner Grocery").contains("2 rows")
                .contains("1 August 2026 to 10 September 2026").contains("Example Energy").contains("1 row").contains("aria-label=\"Leave these uncategorised: ").contains("Leave these uncategorised")
                .contains("href=\"/history-cleanup?sort=amount&amp;page=0\"").contains("aria-current=\"true\"").contains("Back to the review inbox")
;
        assertThat(page).doesNotContain("<script>").doesNotContain("onclick=");
        assertThat(page.indexOf("Corner Grocery")).isLessThan(page.indexOf("Example Energy"));
        assertThat(page).containsPattern("aria-current=\"true\">Settings</a>").containsPattern("aria-current=\"page\">Categories and rules</a>");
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

    private HttpResponse<String> postRaw(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    @Test
    void everyGroupCardHasATickBoxForTheSeveralFormAndALinkToItsRowsAndTheFormListsActiveCategories() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -300, "Example Gym", "X1"));

        String page = get("/history-cleanup").body();

        assertThat(page).contains("<input type=\"checkbox\" form=\"several\" name=\"group\" value=\"private:corner grocery\">")
                .contains("<input type=\"checkbox\" form=\"several\" name=\"group\" value=\"private:example gym\">")
                .contains("Choose Corner Grocery for one category").contains("<form id=\"several\" method=\"post\" action=\"/history-cleanup/several\"")
                .contains("Set on the ticked groups").contains("href=\"/history-cleanup/group/" + idOf("G1") + "?sort=count&amp;page=0\"");
        assertThat(page.substring(page.indexOf("id=\"several\""))).contains(">Groceries</option>");
        assertThat(page).doesNotContain("<script>").doesNotContain("onclick=");
    }

    @Test
    void postingSeveralGroupsSetsTheCategoryOnEveryOldRowRedirectsWithTheCountMakesNoRuleAndOffersNone() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"), row(OLD, -300, "Example Gym", "X1"),
                row(OLD, -400, "Example Energy", "E1"));
        long groceries = categoryByName("Groceries");

        HttpResponse<String> response = postRaw("/history-cleanup/several",
                "group=private%3Acorner+grocery&group=private%3Aexample+gym&category=" + groceries + "&sort=count&page=0");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).contains("/history-cleanup?sort=count&page=0&set=3&at=").endsWith("#set");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isZero();
        String page = get("/history-cleanup?sort=count&page=0&set=3").body();
        assertThat(page).contains("3 transactions were given their category").doesNotContain("Remember this as a rule?");
    }

    @Test
    void aRefusedSeveralGroupsPostShowsTheErrorKeepsTheTicksAndTheCategoryAndStoresNothingBadValuesAreRefused() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -300, "Example Gym", "X1"));
        long business = categoryByName("Business costs");

        HttpResponse<String> wrongScope = postRaw("/history-cleanup/several", "group=private%3Acorner+grocery&category=" + business);
        HttpResponse<String> noGroup = postRaw("/history-cleanup/several", "category=" + categoryByName("Groceries"));
        HttpResponse<String> noCategory = postRaw("/history-cleanup/several", "group=private%3Aexample+gym&category=");

        assertThat(wrongScope.statusCode()).isEqualTo(200);
        assertThat(wrongScope.body()).contains("role=\"alert\"").contains("name=\"group\" value=\"private:corner grocery\" checked=\"checked\"")
                .doesNotContain("value=\"private:example gym\" checked=\"checked\"");
        assertThat(noGroup.statusCode()).isEqualTo(200);
        assertThat(noGroup.body()).contains("role=\"alert\"");
        assertThat(noCategory.body()).contains("value=\"private:example gym\" checked=\"checked\"");
        assertThat(postRaw("/history-cleanup/several", "group=nocolon&category=1").statusCode()).isEqualTo(400);
        assertThat(postRaw("/history-cleanup/several", "group=nonsense%3Aa&category=1").statusCode()).isEqualTo(400);
        assertThat(postRaw("/history-cleanup/several", "group=private%3A+&category=" + categoryByName("Groceries")).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void theRowPageListsTheOldRowsOfOneGroupAllTickedAndPostingSetsOnlyTheTickedOnes() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD.minusDays(1), -100, "Corner Grocery", "G2"), row(OLD.minusDays(2), -300, "Corner Grocery", "G3"),
                row(OLD, -400, "Example Gym", "X1"), row(LocalDate.of(2026, 10, 2), -500, "Corner Grocery", "NEW"));
        long first = idOf("G1");
        long groceries = categoryByName("Groceries");

        String page = get("/history-cleanup/group/" + first + "?sort=count&page=0").body();

        assertThat(page).contains("Old rows of one counterparty").contains("Corner Grocery: 3 old rows without a category")
                .contains("<input type=\"checkbox\" name=\"ids\" value=\"" + first + "\" checked=\"checked\">")
                .doesNotContain("name=\"ids\" value=\"" + idOf("X1") + "\"").doesNotContain("name=\"ids\" value=\"" + idOf("NEW") + "\"")
                .contains("action=\"/history-cleanup/group/" + first + "/category\"").contains(">Groceries</option>");
        assertThat(page).doesNotContain("<script>");
        assertThat(page.indexOf("value=\"" + first + "\"")).isLessThan(page.indexOf("value=\"" + idOf("G3") + "\""));

        HttpResponse<String> set = postRaw("/history-cleanup/group/" + first + "/category",
                "ids=" + first + "&ids=" + idOf("G3") + "&ids=" + idOf("X1") + "&ids=" + idOf("NEW") + "&category=" + groceries + "&sort=count&page=0");

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(set.headers().firstValue("Location").orElseThrow()).contains("/history-cleanup?sort=count&page=0&set=2&at=").endsWith("#set");
        assertThat(categories.assignment(first).has()).isTrue();
        assertThat(categories.assignment(idOf("G3")).has()).isTrue();
        assertThat(categories.assignment(idOf("G2")).has()).isFalse();
        assertThat(categories.assignment(idOf("X1")).has()).isFalse();
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isZero();
    }

    @Test
    void aRefusedRowPagePostShowsTheErrorWithTheTicksAsPostedAndAnUnknownOrUnnamedRowIsNotFound() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"),
                new DeliveredTransaction(OLD, null, -50, "EUR", null, null, "no name", TransactionStatus.BOOKED, "NONAME", "raw"));
        long first = idOf("G1");
        String path = "/history-cleanup/group/" + first + "/category";

        HttpResponse<String> noRows = postRaw(path, "category=" + categoryByName("Groceries"));
        HttpResponse<String> noCategory = postRaw(path, "ids=" + first + "&category=");
        HttpResponse<String> wrongScope = postRaw(path, "ids=" + first + "&category=" + categoryByName("Business costs"));

        assertThat(noRows.statusCode()).isEqualTo(200);
        assertThat(noRows.body()).contains("role=\"alert\"");
        assertThat(noCategory.body()).contains("value=\"" + first + "\" checked=\"checked\"").doesNotContain("value=\"" + idOf("G2") + "\" checked=\"checked\"");
        assertThat(wrongScope.body()).contains("role=\"alert\"");
        assertThat(get("/history-cleanup/group/999999").statusCode()).isEqualTo(404);
        assertThat(get("/history-cleanup/group/" + idOf("NONAME")).statusCode()).isEqualTo(404);
        assertThat(postRaw("/history-cleanup/group/999999/category", "ids=1&category=" + categoryByName("Groceries")).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void aRowPageWhoseRowsWereAllDealtWithSaysSo() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"));
        long first = idOf("G1");
        categories.setHand(first, categoryByName("Groceries"));

        assertThat(get("/history-cleanup/group/" + first).body()).contains("already dealt with");
    }

    // ----- undo (issue #419)

    private static String queryOf(String location) {
        return location.substring(location.indexOf("/history-cleanup"));
    }

    private static Map<String, String> undoForm(String kind, String page) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("kind", kind);
        form.put("at", java.util.regex.Pattern.compile("[?&]at=([^&#]+)").matcher(page).results().findFirst().map(m -> m.group(1)).orElse(""));
        form.put("of", "2");
        form.put("sort", "count");
        form.put("page", "0");
        return form;
    }

    @Test
    void theNoticeAfterASetOffersTheUndoAndUndoingRemovesThatWritesChoices() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"), row(OLD, -300, "Example Gym", "X1"));
        long groceries = categoryByName("Groceries");
        String location = post("/history-cleanup/category", group("corner grocery", String.valueOf(groceries))).headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("&at=").contains("&cat=" + groceries);

        String page = get(queryOf(location)).body();
        assertThat(page).contains("action=\"/history-cleanup/undo\"").contains("name=\"kind\" value=\"set\"").contains(">Undo</button>");

        Map<String, String> form = undoForm("set", location);
        form.put("category", String.valueOf(groceries));
        HttpResponse<String> undone = post("/history-cleanup/undo", form);

        assertThat(undone.statusCode()).isEqualTo(302);
        String back = undone.headers().firstValue("Location").orElseThrow();
        assertThat(back).contains("&undone=2&of=2").endsWith("#undone");
        String after = get(queryOf(back)).body();
        assertThat(after).contains("Undid 2 of 2 rows").contains("Corner Grocery").contains("0 of 3 old rows categorised").doesNotContain("action=\"/history-cleanup/undo\"");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void undoingAfterTheOwnerChangedARowSaysHowManyWereUndone() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"));
        long groceries = categoryByName("Groceries");
        long energy = categoryByName("Energy");
        String location = post("/history-cleanup/category", group("corner grocery", String.valueOf(groceries))).headers().firstValue("Location").orElseThrow();
        categories.setHand(jdbc.sql("select id from transactions where reference = 'G1'").query(Long.class).single(), energy);

        Map<String, String> form = undoForm("set", location);
        form.put("category", String.valueOf(groceries));
        String back = post("/history-cleanup/undo", form).headers().firstValue("Location").orElseThrow();

        assertThat(back).contains("&undone=1&of=2");
        assertThat(get(queryOf(back)).body()).contains("Undid 1 of 2 rows");
        assertThat(jdbc.sql("select category_id from transaction_category").query(Long.class).single()).isEqualTo(energy);
    }

    @Test
    void theNoticeAfterLeavingOffersTheUndoAndItPutsTheRowsBack() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"), row(OLD, -100, "Corner Grocery", "G2"), row(OLD, -300, "Example Gym", "X1"));
        String location = post("/history-cleanup/leave", group("corner grocery", null)).headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("&left=2&at=");

        assertThat(get(queryOf(location)).body()).contains("name=\"kind\" value=\"left\"").contains(">Undo</button>");

        String back = post("/history-cleanup/undo", undoForm("left", location)).headers().firstValue("Location").orElseThrow();

        assertThat(back).contains("&undone=2&of=2");
        String after = get(queryOf(back)).body();
        assertThat(after).contains("Undid 2 of 2 rows").contains("0 of 3 old rows categorised");
        assertThat(after.substring(after.indexOf("class=\"list history-groups\""))).contains("Corner Grocery");
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isZero();
    }

    @Test
    void noUndoIsOfferedWithoutAWriteAndABadUndoIsRefused() throws Exception {
        deliver(row(OLD, -1234, "Corner Grocery", "G1"));

        assertThat(get("/history-cleanup").body()).doesNotContain("/history-cleanup/undo");
        assertThat(get("/history-cleanup?set=0&at=2026-11-15T10:00:00Z&cat=1").body()).doesNotContain("/history-cleanup/undo");
        assertThat(get("/history-cleanup?set=1&at=nonsense&cat=1").body()).doesNotContain("/history-cleanup/undo");
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("kind", "set");
        bad.put("at", "nonsense");
        bad.put("category", "1");
        assertThat(post("/history-cleanup/undo", bad).statusCode()).isEqualTo(400);
        bad.put("at", "2026-11-15T10:00:00Z");
        bad.put("kind", "other");
        assertThat(post("/history-cleanup/undo", bad).statusCode()).isEqualTo(400);
        bad.put("kind", "set");
        bad.remove("category");
        assertThat(post("/history-cleanup/undo", bad).statusCode()).isEqualTo(400);
    }
}
