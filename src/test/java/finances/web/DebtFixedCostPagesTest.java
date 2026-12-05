package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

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
 * The monthly payment of a debt as a fixed cost, through the real application on a temporary data folder (issue #288): offered on the debt's
 * page, the form filled in from the terms, linked when saved, shown with its amount, gone when the owner removes the fixed cost. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DebtFixedCostPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-debt-fixed-cost");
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
    JdbcClient jdbc;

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

    /** A loan with terms of 6.000% and 200.00 a month since 400 days ago and a lender, under a name of its own. */
    private long loan(String name) throws Exception {
        long loan = createAccount(name, "private", "debt", "");
        post("/accounts/" + loan + "/balances", Map.of("amount", "10.000,00", "date", days(5)));
        assertThat(post("/accounts/" + loan + "/terms", Map.of("kind", "general", "from", days(400), "rate", "6", "payment", "200,00")).statusCode())
                .isEqualTo(302);
        assertThat(post("/accounts/" + loan + "/lender", Map.of("name", "Example Bank", "iban", "NL80SHOP0000000102")).statusCode()).isEqualTo(302);
        return loan;
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private static Map<String, String> form(String name, String amount, String debt) {
        return Map.of("name", name, "scope", "private", "amount", amount, "rhythm", "monthly", "firstDue", LocalDate.now().plusDays(10).toString(),
                "counterparty", "Example Bank", "iban", "NL80SHOP0000000102", "debt", debt);
    }

    @Test
    void theDebtPageOffersTheFixedCostAndTheFormIsFilledInFromTheTermsAndTheLender() throws Exception {
        long loan = loan("Offered loan");

        String page = get("/accounts/" + loan).body();
        String formPage = get("/fixed-costs/new?debt=" + loan).body();

        assertThat(page).contains("id=\"debt-fixed-cost-offer\"").contains("Add the monthly payment as a fixed cost")
                .contains("href=\"/fixed-costs/new?debt=" + loan + "\"").doesNotContain("id=\"debt-fixed-cost\"");
        assertThat(formPage).contains("value=\"Offered loan\"").contains("value=\"200.00\"").contains("value=\"Example Bank\"")
                .contains("value=\"NL80SHOP0000000102\"").contains("name=\"debt\" value=\"" + loan + "\"").contains("value=\"" + LocalDate.now().withDayOfMonth(1).plusMonths(1) + "\"");
        assertThat(count("fixed_cost")).as("opening the form stores nothing").isZero();
    }

    @Test
    void savingTheFormMakesTheFixedCostAndLinksItAndTheDebtPageShowsItWithItsAmount() throws Exception {
        long before = count("fixed_cost");
        long loan = loan("Linked loan");

        HttpResponse<String> saved = post("/fixed-costs", form("Linked loan payment", "200.00", Long.toString(loan)));

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(count("fixed_cost")).isEqualTo(before + 1);
        long costId = jdbc.sql("select fixed_cost_id from debt_fixed_cost where account_id = ?").param(loan).query(Long.class).single();
        String page = get("/accounts/" + loan).body();
        assertThat(page).contains("id=\"debt-fixed-cost\"").contains("Monthly payment as a fixed cost: Linked loan payment, €200.00 a month")
                .contains("href=\"/fixed-costs#fixed-cost-" + costId + "\"").doesNotContain("id=\"debt-fixed-cost-offer\"").doesNotContain("The terms say");
        assertThat(get("/fixed-costs").body()).contains("id=\"fixed-cost-" + costId + "\"").contains("Linked loan payment");

        // A second offer is refused while one is linked (a stale tab, a second submit): no second fixed cost, the link stays.
        assertThat(get("/fixed-costs/new?debt=" + loan).statusCode()).isEqualTo(400);
        assertThat(post("/fixed-costs", form("Second payment", "200.00", Long.toString(loan))).statusCode()).isEqualTo(400);
        assertThat(count("fixed_cost")).isEqualTo(before + 1);
        assertThat(jdbc.sql("select fixed_cost_id from debt_fixed_cost where account_id = ?").param(loan).query(Long.class).single()).isEqualTo(costId);

        // The terms change: the fixed cost does not follow them, and the page says so.
        post("/accounts/" + loan + "/terms", Map.of("from", days(0), "rate", "6", "payment", "250,00"));
        assertThat(get("/accounts/" + loan).body()).contains("The terms say €250.00 a month now.");

        // The owner removes the fixed cost: the link goes with it and the offer is back.
        assertThat(post("/fixed-costs/" + costId + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(count("debt_fixed_cost")).isZero();
        assertThat(get("/accounts/" + loan).body()).contains("id=\"debt-fixed-cost-offer\"").doesNotContain("id=\"debt-fixed-cost\"");
    }

    @Test
    void aDebtWithoutAPaymentInForceOffersNothingAndTheFormIsRefused() throws Exception {
        long bare = createAccount("Bare loan", "private", "debt", "");
        long paused = createAccount("Paused loan", "private", "debt", "");
        assertThat(post("/accounts/" + paused + "/terms", Map.of("kind", "student", "from", days(30), "rate", "2", "payment", "0,00")).statusCode())
                .isEqualTo(302);

        for (long debt : new long[] {bare, paused}) {
            assertThat(get("/accounts/" + debt).body()).doesNotContain("debt-fixed-cost");
            HttpResponse<String> refused = get("/fixed-costs/new?debt=" + debt);
            assertThat(refused.statusCode()).isEqualTo(400);
            assertThat(refused.body()).doesNotContain("name=\"debt\"");
        }
        assertThat(get("/fixed-costs/new?debt=" + paused).body()).contains("The terms in force have no monthly payment, so there is nothing to make a fixed cost of.");
    }

    @Test
    void savingForAnAccountThatIsNoDebtIsRefusedAndStoresNothing() throws Exception {
        long before = count("fixed_cost");
        long current = createAccount("Plain current", "private", "current", "");

        HttpResponse<String> refused = post("/fixed-costs", form("Not a loan", "20.00", Long.toString(current)));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(count("fixed_cost")).isEqualTo(before);
        assertThat(count("debt_fixed_cost")).isZero();
        HttpResponse<String> garbage = post("/fixed-costs", form("Not a loan", "20.00", "abc"));
        assertThat(garbage.statusCode()).isEqualTo(400);
        assertThat(count("fixed_cost")).isEqualTo(before);
    }

    @Test
    void aLinkThatFailsAfterTheCreateLeavesNoNewFixedCost() throws Exception {
        long before = count("fixed_cost");
        long loan = loan("Failing link loan");
        jdbc.sql("create trigger refuse_debt_fixed_cost before insert on debt_fixed_cost begin select raise(abort, 'refused'); end").update();
        try {
            HttpResponse<String> saved = post("/fixed-costs", form("Failing link payment", "200.00", Long.toString(loan)));

            assertThat(saved.statusCode()).isGreaterThanOrEqualTo(400);
        } finally {
            jdbc.sql("drop trigger refuse_debt_fixed_cost").update();
        }

        assertThat(count("fixed_cost")).as("the create and the link are one transaction").isEqualTo(before);
        assertThat(count("debt_fixed_cost")).isZero();
    }
}
