package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.Scope;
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
import java.time.Clock;
import java.time.LocalDate;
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

/**
 * What the owner does by hand on the fixed costs page, through the real application on a temporary data folder (issues #68, #67 and
 * #183): choose the payment of a month, tick next month early, and read the history of past months. Dates are built from today, so
 * the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FixedCostsByHandPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-fixed-costs-by-hand");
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

    @Autowired
    AccountService accounts;

    @Autowired
    Clock clock;

    @Autowired
    TransactionService transactions;

    @Autowired
    FixedCostService fixedCosts;

    @Autowired
    FixedCostProposalService proposals;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match",
                "transaction_category", "fixed_cost", "reservation", "fixed_cost_proposal_exclusion", "fixed_cost_proposal_charge",
                "fixed_cost_proposal", "fixed_cost_rejection", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static Map<String, String> form(String name, String scope, String amount, String rhythm, String firstDue) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("scope", scope);
        form.put("amount", amount);
        form.put("rhythm", rhythm);
        form.put("firstDue", firstDue);
        return form;
    }

    private long idOf(String name) {
        return jdbc.sql("select id from fixed_cost where name = ?").param(name).query(Long.class).single();
    }

    private long deliver(long account, LocalDate booked, long cents, String name, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(booked, null, cents, "EUR", name, "NL10SHOP0000000101",
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    /** A fixed cost of 100.00 a month charged today's day of the month, first charged a month ago, with a counterparty. */
    private long addEnergy() throws Exception {
        return addEnergy(1);
    }

    private long addEnergy(int monthsBack) throws Exception {
        Map<String, String> energy = form("Example Energy", "private", "100.00", "monthly", today().minusMonths(monthsBack).toString());
        energy.put("iban", "NL10SHOP0000000101");
        assertThat(post("/fixed-costs", energy).statusCode()).isEqualTo(302);
        return idOf("Example Energy");
    }

    // ----- #68: choose the payment by hand

    @Test
    void theOwnerChoosesTheTransactionOfAMonthAndChangesItAgain() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long id = addEnergy();
        long half = deliver(account, today(), -5000, "Example Energy", "REF-HALF");
        long other = deliver(account, today().minusDays(1), -9000, "Example Gym", "REF-OTHER");

        assertThat(get("/fixed-costs/" + id).body()).contains("href=\"/fixed-costs/" + id + "/match\"").contains("Choose the payment");
        String picker = get("/fixed-costs/" + id + "/match").body();
        assertThat(picker).contains("Choose the payment of Example Energy").contains("value=\"" + half + "\"").contains("value=\"" + other + "\"")
                .contains("€50.00").contains("€90.00").contains("Likely match");

        assertThat(post("/fixed-costs/" + id + "/match", Map.of("transaction", Long.toString(half))).statusCode()).isEqualTo(302);
        String page = get("/fixed-costs/" + id).body();
        assertThat(page).as("a different amount is a price change to answer, as for any linked charge").contains("Price changed")
                .contains("paid by a transaction booked " + DateText.longDate(today()) + ": €50.00").contains("Not paid after all");
        assertThat(get("/fixed-costs/" + id + "/match").body()).contains("Linked now").contains("checked");

        assertThat(post("/fixed-costs/" + id + "/match", Map.of("transaction", Long.toString(other))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs/" + id).body()).contains("paid by a transaction booked " + DateText.longDate(today().minusDays(1)) + ": €90.00");
    }

    @Test
    void theMatchPageUsesTheSameChoicesAsTheClosePageAndFoldsTheLongRest() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long id = addEnergy();
        long likely = deliver(account, today(), -10000, "Example Energy", "REF-LIKELY");
        for (int i = 0; i < 12; i++) {
            deliver(account, today().minusDays(2 + i), -(1000 + i), "Example Gym", "REF-O" + i);
        }

        String page = get("/fixed-costs/" + id + "/match").body();

        assertThat(page).contains("class=\"check choice likely\"").contains("class=\"list payments choices\"")
                .containsPattern("<span class=\"fc-sign\" aria-hidden=\"true\">[^<]*</span><span>Likely match</span>");
        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(fold).isPositive();
        assertThat(page.indexOf("value=\"" + likely + "\"")).isLessThan(fold);
        assertThat(page).contains("Other recent payments (6)");
        assertThat(page.substring(0, fold).split("type=\"radio\"", -1).length - 1).isEqualTo(7);
        assertThat(page.indexOf("name=\"transaction\"")).isLessThan(fold);
    }

    @Test
    void aRefusedChoiceShowsTheReasonAndChangesNothing() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long id = addEnergy();
        long incoming = deliver(account, today(), 5000, "Example Client BV", "REF-IN");

        HttpResponse<String> refused = post("/fixed-costs/" + id + "/match", Map.of("transaction", Long.toString(incoming)));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("This is not a booked payment of this scope.");
        HttpResponse<String> unreadable = post("/fixed-costs/" + id + "/match", Map.of("transaction", "x"));
        assertThat(unreadable.statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).isZero();
        assertThat(get("/fixed-costs/999999/match").statusCode()).isEqualTo(404);
    }

    @Test
    void aFixedCostThatIsPausedHasNoPickerAndNoLink() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        long id = addEnergy();
        assertThat(post("/fixed-costs/" + id + "/pause", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/fixed-costs/" + id + "/match").statusCode()).isEqualTo(400);
        assertThat(get("/fixed-costs").body()).doesNotContain("/match\"");
    }

    // ----- #67: tick next month early

    @Test
    void theOwnerTicksNextMonthEarlyAndTakesItBack() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        long id = addEnergy();
        String row = get("/fixed-costs/" + id).body();
        assertThat(row).contains("action=\"/fixed-costs/" + id + "/tick-next\"").contains("Mark next month as paid")
                .doesNotContain("marked as paid already");

        assertThat(post("/fixed-costs/" + id + "/tick-next", Map.of()).statusCode()).isEqualTo(302);
        row = get("/fixed-costs/" + id).body();
        assertThat(row).contains("next month marked as paid already").contains("action=\"/fixed-costs/" + id + "/untick-next\"")
                .contains("Next month not paid after all").doesNotContain("/tick-next\"");
        assertThat(row).as("this month is untouched").contains("Still to come this month");

        assertThat(post("/fixed-costs/" + id + "/untick-next", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs/" + id).body()).doesNotContain("marked as paid already").contains("/tick-next\"");
    }

    @Test
    void aYearlyFixedCostHasNoNextMonthButtonAndAPostIsRefused() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Insurance", "private", "120,00", "yearly", today().minusMonths(2).toString())).statusCode())
                .isEqualTo(302);
        long id = idOf("Example Insurance");

        assertThat(get("/fixed-costs").body()).doesNotContain("/tick-next");
        assertThat(get("/fixed-costs/" + id).body()).doesNotContain("/tick-next");
        HttpResponse<String> refused = post("/fixed-costs/" + id + "/tick-next", Map.of());
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("This fixed cost is not charged next month.");
        assertThat(jdbc.sql("select count(*) from fixed_cost_paid").query(Integer.class).single()).isZero();
    }

    // ----- #183: payment history per fixed cost

    @Test
    void thePastMonthsOfAFixedCostAreListedOnItsPageWithTheTransactionThatPaidThem() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long paid = deliver(account, today().minusMonths(1), -10000, "Example Energy", "REF-PAST");
        long id = addEnergy(3);
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, ?, '2026-01-01T00:00:00Z')")
                .params(id, java.time.YearMonth.from(today().minusMonths(2)).toString()).update();

        String row = get("/fixed-costs/" + id).body();

        assertThat(row).contains("fixed-cost-history").contains("id=\"past-months\"");
        assertThat(row).contains("paid by a transaction").contains("href=\"/transactions/" + paid + "\"")
                .contains("booked " + DateText.longDate(today().minusMonths(1)) + ": €100.00").contains("marked as paid");
        assertThat(row.indexOf("paid by a transaction")).as("newest first").isLessThan(row.indexOf("marked as paid"));
    }

    @Test
    void aFixedCostWithNoPastChargeHasNoHistoryList() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);

        long id = idOf("Example Gym");
        assertThat(get("/fixed-costs").body()).doesNotContain("fixed-cost-history");
        assertThat(get("/fixed-costs/" + id).body()).doesNotContain("fixed-cost-history").contains("Nothing was charged before this month yet.");
    }

    // ----- #387: a category for every uncategorised fixed cost in bulk

    private void categoriseEnergyPayment(long account, String reference) {
        jdbc.sql("insert into category (id, name, scope, created_at) values (900, 'Test energy', 'private', '2026-01-01T10:00:00Z') "
                + "on conflict(id) do nothing").update();
        long payment = deliver(account, today(), -10000, "Example Energy", reference);
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, 900, '2026-06-16T10:00:00Z')")
                .param(payment).update();
    }

    @Test
    void theOwnerConfirmsTheProposedCategoriesInBulkAndTheyAreStoredOnlyThen() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        categoriseEnergyPayment(account, "REF-E");
        long id = addEnergy();
        assertThat(jdbc.sql("select category_id from fixed_cost where id = ?").param(id).query(Long.class).optional().orElse(null)).isNull();

        String list = get("/fixed-costs").body();
        assertThat(list).contains("1 fixed cost can get a category").contains("href=\"/fixed-costs/categories\"");
        String page = get("/fixed-costs/categories").body();
        // Issue #851: the confirm button is the one main action; Cancel is the quiet default button.
        assertThat(page.split("class=\"filled\"", -1).length - 1).as("one filled button").isEqualTo(1);
        assertThat(page).doesNotContain("secondary").doesNotContain("outlined");
        assertThat(page).contains("Categories for fixed costs").contains("Example Energy").contains("Category: Test energy")
                .contains("name=\"pick\" value=\"" + id + ":900\"").contains("Give it this category");
        assertThat(jdbc.sql("select category_id from fixed_cost where id = ?").param(id).query(Long.class).optional().orElse(null))
                .as("viewing the proposals stores nothing").isNull();

        HttpResponse<String> done = post("/fixed-costs/categories", Map.of("pick", id + ":900"));
        assertThat(done.statusCode()).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElseThrow()).contains("/fixed-costs?categorised=1");
        assertThat(jdbc.sql("select category_id from fixed_cost where id = ?").param(id).query(Long.class).single()).isEqualTo(900L);
        String after = get("/fixed-costs?categorised=1").body();
        assertThat(after).contains("One fixed cost got a category").doesNotContain("can get a category");
        assertThat(get("/fixed-costs/categories").statusCode()).as("nothing left to propose: back to the list").isEqualTo(302);
    }

    @Test
    void aChangedProposalIsRefusedAndShownAgain() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        categoriseEnergyPayment(account, "REF-E");
        long id = addEnergy();

        HttpResponse<String> refused = post("/fixed-costs/categories", Map.of("pick", id + ":777"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The proposals changed since they were shown.").contains("Category: Test energy");
        assertThat(post("/fixed-costs/categories", Map.of("pick", "garbage")).statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select category_id from fixed_cost where id = ?").param(id).query(Long.class).optional().orElse(null)).isNull();
    }

    // ----- #133: exclude single charges from a proposal

    private long telecomCharge(LocalDate day, String reference) {
        return deliver(accounts.everyAccount().getFirst().id(), day, -2000, "Example Telecom", reference);
    }

    @Test
    void theOwnerExcludesAnExtraChargeFromAProposalAndCountsItAgain() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        long extra = telecomCharge(today().minusMonths(2).plusDays(3), "REF-X");
        telecomCharge(today().minusMonths(3), "REF-3");
        telecomCharge(today().minusMonths(2), "REF-2");
        telecomCharge(today().minusMonths(1), "REF-1");
        telecomCharge(today(), "REF-0");
        proposals.detect();

        assertThat(get("/fixed-costs").body()).contains("Found in your transactions (1)").contains("href=\"/fixed-costs/proposals\"");
        String page = get("/fixed-costs/proposals").body();
        assertThat(page).contains("Found in your transactions (1)").contains("/fixed-costs/proposals/")
                .contains("/charges/" + extra + "/exclude").contains("Not part of it").contains("3 charges");
        long proposal = proposals.proposals().getFirst().id();

        HttpResponse<String> excluded = post("/fixed-costs/proposals/" + proposal + "/charges/" + extra + "/exclude", Map.of());
        assertThat(excluded.statusCode()).isEqualTo(302);
        assertThat(excluded.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs/proposals");
        String after = get("/fixed-costs/proposals").body();
        assertThat(after).contains("4 charges").doesNotContain("/charges/" + extra + "/exclude").contains("Charges left out of proposals (1)")
                .contains("action=\"/fixed-costs/exclusions/" + extra + "/undo\"").contains("Count it again");

        assertThat(post("/fixed-costs/exclusions/" + extra + "/undo", Map.of()).statusCode()).isEqualTo(302);
        String back = get("/fixed-costs/proposals").body();
        assertThat(back).doesNotContain("Charges left out of proposals").contains("/charges/" + extra + "/exclude");
    }

    @Test
    void aStaleExcludeOrUndoIsRefusedWithAReason() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);

        HttpResponse<String> exclude = post("/fixed-costs/proposals/999/charges/1/exclude", Map.of());
        assertThat(exclude.statusCode()).isEqualTo(400);
        assertThat(exclude.body()).contains("This proposal is no longer open");
        HttpResponse<String> undo = post("/fixed-costs/exclusions/1/undo", Map.of());
        assertThat(undo.statusCode()).isEqualTo(400);
        assertThat(undo.body()).contains("This exclusion does not exist any more.");
    }
}
