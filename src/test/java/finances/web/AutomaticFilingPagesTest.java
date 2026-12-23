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
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Payments filed automatically, through the real application: where they are marked and how one tap corrects them. Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AutomaticFilingPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-filing");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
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
    private long groceries;
    private long eatingOut;

    @BeforeEach
    void empty() {
        for (String table : List.of("transaction_category", "transaction_no_category", "transaction_review_skip", "transactions")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        account = accounts.addManual("Filing Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        groceries = category("Groceries");
        eatingOut = category("Eating out");
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private void pay(String reference, String counterparty) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(DAY, null, -1234, "EUR", counterparty, null, "Card " + reference,
                TransactionStatus.BOOKED, reference, "raw")));
        categories.categoriseNew();
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private String get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private String post(String path, Map<String, Object> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(String.valueOf(e.getValue()), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpResponse<String> answer = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as(path).isEqualTo(302);
        return answer.headers().firstValue("Location").orElseThrow().replaceFirst("^http://[^/]+", "");
    }

    private static String filedOf(String page) {
        int from = page.indexOf("<details id=\"filed\"");
        return from < 0 ? "" : page.substring(from, page.indexOf("</details>", from));
    }

    @Test
    void theSecondEqualAnswerSaysSoAndLaterPaymentsAreListedUnderToDo() throws Exception {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        String first = post("/review/" + idOf("A1") + "/category", Map.of("category", groceries, "view", "one", "at", "0"));
        assertThat(get(first)).contains("Corner Grocery: Groceries").doesNotContain("filed automatically");
        String second = post("/review/" + idOf("A2") + "/category", Map.of("category", groceries, "view", "one", "at", "0"));
        assertThat(get(second)).contains("Later payments to this payee are filed automatically.");

        pay("NEW", "Corner Grocery");
        String empty = get("/review?view=one");
        assertThat(empty).as("nothing is left to ask").contains("Nothing to review");
        assertThat(filedOf(empty)).contains("open=\"open\"").contains("Filed automatically: 1").contains("Corner Grocery").contains("Groceries")
                .contains("/review/" + idOf("NEW") + "/category").contains("Not right?").doesNotContain("See all");
        assertThat(filedOf(get("/review?view=list"))).as("the list has it too").contains("Filed automatically: 1");

        pay("OTHER", "Example Gym");
        assertThat(filedOf(get("/review?view=one"))).as("folded while something waits").isNotEmpty().doesNotContain("open=\"open\"");
    }

    @Test
    void oneTapUnderToDoCorrectsIt() throws Exception {
        familiar();
        pay("NEW", "Corner Grocery");
        String filed = filedOf(get("/review?view=one"));
        assertThat(filed.split("class=\"pill\"", -1)).as("two other categories, and a link to all of them").hasSize(3);
        assertThat(filed).as("not the one it has").doesNotContain("value=\"" + groceries + "\"");
        String back = post("/review/" + idOf("NEW") + "/category", Map.of("category", eatingOut, "view", "one", "at", "0"));
        String page = get(back);
        assertThat(page).contains("Corner Grocery: Eating out").doesNotContain("Later payments to this payee");
        assertThat(filedOf(page)).isEmpty();
        pay("NEXT", "Corner Grocery");
        assertThat(get("/review?view=one")).as("asked again after a correction").contains("Card NEXT");
    }

    @Test
    void thePaymentItselfSaysItWasFiledAndOffersTheOtherCategories() throws Exception {
        familiar();
        pay("NEW", "Corner Grocery");
        long id = idOf("NEW");
        String page = get("/transactions/" + id);
        assertThat(page).contains("filed automatically").contains("You had chosen the same category for this payee twice").contains("Not right? Choose another")
                .contains("value=\"" + eatingOut + "\" class=\"pill\"").doesNotContain("The rule that set it").doesNotContain("Remove my choice");
        String back = post("/transactions/" + id + "/category", Map.of("category", eatingOut));
        assertThat(get(back)).contains("set by you").doesNotContain("Not right? Choose another");
        assertThat(get("/transactions/" + idOf("A1"))).as("a choice of the owner has no such line").doesNotContain("Not right? Choose another");
    }

    @Test
    void theTransactionsPageMarksAndFiltersThem() throws Exception {
        familiar();
        for (int i = 0; i < 6; i++) {
            pay("N" + i, "Corner Grocery");
        }
        pay("OTHER", "Example Gym");
        assertThat(get("/transactions")).contains("filed automatically").contains("Example Gym");
        String filtered = get("/transactions?category=filed");
        assertThat(filtered).contains("6 transactions").doesNotContain("Example Gym").contains("<option value=\"filed\" selected=\"selected\">")
                .as("the filter in use has a way to take it off").containsPattern("<a class=\"tag\" href=\"/transactions\"><span>[^<]*filed automatically");
        String filed = filedOf(get("/review?view=one"));
        assertThat(filed).contains("Filed automatically: 6").contains("See all 6").contains("/transactions?category=filed");
        assertThat(filed.split("<li>", -1)).as("the five newest").hasSize(6);
    }

    /** Groceries was chosen for Corner Grocery in two separate answers. */
    private void familiar() {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.setHand(idOf("A1"), groceries);
        categories.setHand(idOf("A2"), groceries);
    }
}
