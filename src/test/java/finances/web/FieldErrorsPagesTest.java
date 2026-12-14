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
import java.util.LinkedHashMap;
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
 * A refusal of the forms outside Settings is shown next to the field it belongs to (issue #651), the way the Settings group does since #316: the box on
 * top links to the field, the same words stand beside it, and the field is {@code aria-invalid} and described by them. One test per form, through the
 * real application. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FieldErrorsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-fielderrors");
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

    private long createAccount(String name, String kind) throws Exception {
        HttpResponse<String> response = post("/accounts", Map.of("name", name, "scope", "private", "kind", kind, "iban", ""));
        assertThat(response.statusCode()).isEqualTo(302);
        Matcher id = Pattern.compile("/accounts/(\\d+)$").matcher(response.headers().firstValue("Location").orElseThrow());
        assertThat(id.find()).isTrue();
        return Long.parseLong(id.group(1));
    }

    private static String today() {
        return LocalDate.now().toString();
    }

    private static Map<String, String> of(String... pairs) {
        Map<String, String> form = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            form.put(pairs[i], pairs[i + 1]);
        }
        return form;
    }

    /** The refusal names {@code field}: the link on top, the message beside it, the field marked and described by it, and no other field marked. */
    static void assertNamesField(HttpResponse<String> refused, String field) {
        String body = refused.body();
        assertThat(refused.statusCode()).as("status").isBetween(200, 400);
        assertThat(body).as("the box links to the field").containsPattern(Pattern.compile("<a class=\"error-link\" href=\"#" + field + "\">Go to the field</a>"));
        assertThat(body).as("the message beside the field").containsPattern(Pattern.compile("<p id=\"" + field + "-error\" class=\"field-error\">"));
        assertThat(body).as("the field is marked").containsPattern(Pattern.compile("<(?:input|select|fieldset)\\b[^>]*\\bid=\"" + field + "\"[^>]*aria-invalid=\"true\""));
        assertThat(body).as("the field is described by it").containsPattern(
                Pattern.compile("<(?:input|select|fieldset)\\b[^>]*\\bid=\"" + field + "\"[^>]*aria-describedby=\"(?:[^\"]* )?" + field + "-error(?: [^\"]*)?\""));
        assertThat(body).as("one field is marked").containsOnlyOnce("aria-invalid=\"true\"");
    }

    /** A refusal of the form as a whole: the box on top, no link and no field marked. */
    static void assertNamesNoField(HttpResponse<String> refused) {
        assertThat(refused.body()).contains("class=\"error\" role=\"alert\"").doesNotContain("class=\"error-link\"").doesNotContain("aria-invalid=\"true\"")
                .doesNotContain("class=\"field-error\"");
    }

    @Test
    void theAccountFormNamesTheFieldOfItsRefusal() throws Exception {
        assertNamesField(post("/accounts", of("name", "", "scope", "private", "kind", "current", "iban", "")), "name");
        assertNamesField(post("/accounts", of("name", "Sam current", "scope", "private", "kind", "current", "iban", "not an iban")), "iban");
        assertNamesField(post("/accounts", of("name", "Sam current", "scope", "private", "kind", "current", "iban", "", "source", "bank")), "source");
        long id = createAccount("Edited account", "current");
        assertNamesField(post("/accounts/" + id, of("name", "", "scope", "private", "kind", "current", "iban", "")), "name");
    }

    @Test
    void theBalanceFormsNameTheFieldOfTheirRefusal() throws Exception {
        long id = createAccount("Balance account", "current");

        assertNamesField(post("/accounts/" + id + "/balances", of("amount", "10", "date", LocalDate.now().plusDays(2).toString())), "date");
        assertNamesField(post("/accounts/" + id + "/balances", of("amount", "1,234", "date", today())), "amount");
        assertThat(post("/accounts/" + id + "/balances", of("amount", "10", "date", today())).statusCode()).isEqualTo(302);
        long entry = jdbc.sql("select id from balance where account_id = ?").param(id).query(Long.class).single();
        assertNamesField(post("/accounts/" + id + "/balances/" + entry, of("amount", "abc", "date", today())), "amount");
        assertNamesField(post("/accounts/" + id + "/balances/" + entry, of("amount", "10", "date", LocalDate.now().plusDays(2).toString())), "date");
    }

    @Test
    void theInvestmentFlowFormsNameTheFieldOfTheirRefusal() throws Exception {
        long fund = createAccount("Flow fund", "investment");

        assertNamesField(post("/accounts/" + fund + "/flows", of("amount", "0", "direction", "deposit", "date", today())), "flowAmount");
        assertNamesField(post("/accounts/" + fund + "/flows", of("amount", "5", "direction", "deposit", "date", LocalDate.now().plusDays(3).toString())),
                "flowDate");
        assertThat(post("/accounts/" + fund + "/flows", of("amount", "5", "direction", "deposit", "date", today())).statusCode()).isEqualTo(302);
        long flow = jdbc.sql("select id from investment_flow where account_id = ?").param(fund).query(Long.class).single();
        assertNamesField(post("/accounts/" + fund + "/flows/" + flow, of("amount", "0", "direction", "deposit", "date", today())), "amount");
        assertNamesField(post("/accounts/" + fund + "/flows/" + flow, of("amount", "5", "direction", "deposit", "date", "")), "date");
    }

    @Test
    void theDebtTermsAndLenderFormsNameTheFieldOfTheirRefusal() throws Exception {
        long loan = createAccount("Terms loan", "debt");

        assertNamesField(post("/accounts/" + loan + "/terms", of("kind", "general", "from", today(), "rate", "abc", "payment", "10")), "termsRate");
        assertNamesField(post("/accounts/" + loan + "/terms", of("kind", "general", "from", "", "rate", "3", "payment", "10")), "termsFrom");
        assertThat(post("/accounts/" + loan + "/terms", of("kind", "general", "from", today(), "rate", "3", "payment", "10")).statusCode()).isEqualTo(302);
        long terms = jdbc.sql("select id from debt_terms where account_id = ?").param(loan).query(Long.class).single();
        assertNamesField(post("/accounts/" + loan + "/terms/" + terms, of("from", today(), "rate", "abc", "payment", "10")), "rate");
        assertNamesField(post("/accounts/" + loan + "/lender", of("name", "Example Bank", "iban", "not an iban")), "lenderIban");
    }

    @Test
    void theReservationFormsNameTheFieldOfTheirRefusal() throws Exception {
        String due = LocalDate.now().plusDays(60).toString();

        assertNamesField(post("/reservations", of("name", "  ", "scope", "private", "amount", "10,00", "due", due)), "name");
        assertNamesField(post("/reservations", of("name", "Example Insurance premium", "scope", "private", "amount", "0", "due", due)), "amount");
        assertNamesField(post("/reservations", of("name", "Example Insurance premium", "scope", "private", "amount", "10,00", "due", "")), "due");
        assertThat(post("/reservations", of("name", "Example Gym", "scope", "private", "amount", "120,00", "due", due)).statusCode()).isEqualTo(302);
        long id = jdbc.sql("select id from reservation where name = 'Example Gym'").query(Long.class).single();
        assertNamesField(post("/reservations/" + id, of("name", "", "scope", "private", "amount", "120,00", "due", due)), "name");
        assertNamesField(post("/reservations/" + id + "/reserved", of("reserved", "999999,00")), "setReserved");
        assertNamesField(post("/reservations", of("name", "Example Landlord", "scope", "private", "amount", "50,00", "due", due, "reserved", "abc")), "reserved");
        assertNamesField(post("/reservations", of("name", "Example Landlord", "scope", "private", "amount", "abc", "due", due, "reserved", "5,00")), "amount");
        assertNamesField(post("/reservations", of("name", "Example Landlord", "scope", "private", "amount", "", "due", due)), "amount");
    }

    @Test
    void theFixedCostFormNamesTheFieldOfItsRefusal() throws Exception {
        String due = today();

        assertNamesField(post("/fixed-costs", of("name", "", "scope", "private", "amount", "12.34", "rhythm", "monthly", "firstDue", due)), "name");
        assertNamesField(post("/fixed-costs", of("name", "Example Telecom", "scope", "private", "amount", "0", "rhythm", "monthly", "firstDue", due)),
                "amount");
        assertNamesField(post("/fixed-costs", of("name", "Example Telecom", "scope", "private", "amount", "12.34", "rhythm", "monthly", "firstDue", "")),
                "firstDue");
        assertThat(post("/fixed-costs", of("name", "Example Energy", "scope", "private", "amount", "12.34", "rhythm", "monthly", "firstDue", due)).statusCode())
                .isEqualTo(302);
        long id = jdbc.sql("select id from fixed_cost where name = 'Example Energy'").query(Long.class).single();
        assertNamesField(post("/fixed-costs/" + id, of("name", "", "scope", "private", "amount", "12.34", "rhythm", "monthly", "firstDue", due)), "name");
    }

    @Test
    void theIncomeSourceFormNamesTheFieldOfItsRefusal() throws Exception {
        String due = today();

        assertNamesField(post("/income", of("name", "", "kind", "repeating", "amount", "100,00", "rhythm", "monthly", "firstDue", due)), "name");
        assertNamesField(post("/income", of("name", "Monthly allowance", "kind", "repeating", "amount", "", "rhythm", "monthly", "firstDue", due)), "amount");
        assertNamesField(post("/income", of("name", "Pay", "kind", "irregular", "amount", "", "rhythm", "", "firstDue", "", "expected", "abc", "expectedMonth",
                today().substring(0, 7))), "expected");
        assertNamesField(post("/income", of("name", "Monthly allowance", "kind", "repeating", "amount", "100,00", "rhythm", "monthly", "firstDue", "")),
                "firstDue");
        assertThat(post("/income", of("name", "Pocket money", "kind", "repeating", "amount", "100,00", "rhythm", "monthly", "firstDue", due)).statusCode())
                .isEqualTo(302);
        long id = jdbc.sql("select id from income_source where name = 'Pocket money'").query(Long.class).single();
        assertNamesField(post("/income/" + id, of("name", "", "kind", "repeating", "amount", "100,00", "rhythm", "monthly", "firstDue", due)), "name");
    }

    @Test
    void theGoalFormsNameTheFieldOfTheirRefusal() throws Exception {
        long savings = createAccount("Goal savings", "savings");
        String account = Long.toString(savings);

        assertNamesField(post("/goals", of("account", account, "name", "", "target", "100.00", "date", "", "share", "")), "name");
        assertNamesField(post("/goals", of("account", account, "name", "New bike", "target", "0", "date", "", "share", "")), "target");
        assertNamesField(post("/goals", of("account", account, "name", "New bike", "target", "100.00", "date", "2000-01-01", "share", "")), "date");
        assertNamesField(post("/goals", of("account", account, "name", "New bike", "target", "100.00", "date", "", "share", "abc")), "share");
        assertNamesField(post("/goals", of("account", account, "name", "New bike", "target", "abc", "date", "", "share", "50.00")), "target");
        assertThat(post("/goals", of("account", account, "name", "Holiday", "target", "100.00", "date", "", "share", "")).statusCode()).isEqualTo(302);
        long id = jdbc.sql("select id from savings_goal where name = 'Holiday'").query(Long.class).single();
        assertNamesField(post("/goals/" + id, of("name", "", "target", "100.00", "date", "", "share", "")), "name");
    }

    @Test
    void theBudgetFormsNameTheFieldOfTheirRefusal() throws Exception {
        long category = jdbc.sql("select id from category where name = 'Groceries'").query(Long.class).single();

        assertNamesField(post("/budgets", of("category", Long.toString(category), "amount", "abc", "from", "")), "budget-amount");
        assertThat(post("/budgets", of("category", Long.toString(category), "amount", "400,00", "from", "")).statusCode()).isEqualTo(302);
        assertNamesField(post("/budgets/" + category + "/limit", of("amount", "abc", "from", "")), "limit-" + category);
        assertThat(get("/budgets").body()).doesNotContain("aria-invalid=\"true\"");
    }

    @Test
    void aRefusalThatBelongsToNoFieldIsOnlyTheBoxOnTop() throws Exception {
        long id = createAccount("Archived account", "current");
        assertThat(post("/accounts/" + id + "/balances", of("amount", "10", "date", today())).statusCode()).isEqualTo(302);
        long entry = jdbc.sql("select id from balance where account_id = ?").param(id).query(Long.class).single();
        assertThat(post("/accounts/" + id + "/archive", of()).statusCode()).isEqualTo(302);

        HttpResponse<String> refused = post("/accounts/" + id + "/balances/" + entry, of("amount", "20", "date", today()));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertNamesNoField(refused);
    }

    @Test
    void everyControlKeepsRoomAboveItWhenJumpedTo() throws Exception {
        String css = get("/app.css").body();

        assertThat(css).contains("input, select, textarea { scroll-margin-top: calc(var(--tap) + var(--space-5)); }");
    }
}
