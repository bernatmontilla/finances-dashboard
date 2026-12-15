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
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The page of one fixed cost and the list that leads to it (issue #727): decisions first, rows without forms, every action on the cost's own page,
 * proposals on their own page. Dates are built from today, so the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FixedCostPagePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-fixed-cost-page");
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
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_match", "transaction_category", "fixed_cost", "reservation", "after_tax_reserved", "after_tax_value",
                "after_tax_fetch", "sync_run", "bank_account", "bank_consent", "fixed_cost_proposal", "fixed_cost_rejection", "transactions", "balance", "account"}) {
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

    private static String headlineAmount(String page, String title) {
        int at = page.indexOf(">" + title + "<");
        assertThat(at).as("a headline titled " + title).isGreaterThanOrEqualTo(0);
        Matcher amount = Pattern.compile("<p class=\"headline-amount[^\"]*\">.*?>(-?€[\\d,.]+)<", Pattern.DOTALL).matcher(page.substring(at));
        assertThat(amount.find()).isTrue();
        return amount.group(1);
    }

    /** The overview with its headline section cut out, to look at what comes after the headline numbers. */
    private static String afterHeadlines(String overview) {
        return overview.substring(overview.indexOf("</section>", overview.indexOf("id=\"headlines\"")));
    }

    private void deliverEnergy(long account, LocalDate booked, long cents, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(booked, null, cents, "EUR", "Example Energy",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
    }

    private void addEnergy() throws Exception {
        Map<String, String> energy = form("Example Energy", "private", "100.00", "monthly", today().toString());
        energy.put("iban", "NL10SHOP0000000101");
        assertThat(post("/fixed-costs", energy).statusCode()).isEqualTo(302);
    }

    private static String rowOf(String page, long id) {
        Matcher matcher = Pattern.compile("<li id=\"fixed-cost-" + id + "\">.*?</li>", Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as("a row for fixed cost " + id).isTrue();
        return matcher.group();
    }

    @Test
    void aRowIsOneLinkToTheCostsPageWithNoFormAndKeepsItsAnchor() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");

        String row = rowOf(get("/fixed-costs").body(), id);

        assertThat(row).contains("href=\"/fixed-costs/" + id + "\"").contains("class=\"date-row\"").contains("class=\"date-tile\"").doesNotContain("<form")
                .doesNotContain("<button").contains("Example Gym").contains("€10.00");
    }

    @Test
    void theListHasTheSummaryWithItsCountAndAgeThenStillToComeAndPaid() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Landlord rent", "private", "100,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long rent = idOf("Example Landlord rent");
        long gym = idOf("Example Gym");
        assertThat(post("/fixed-costs/" + rent + "/tick", Map.of()).statusCode()).isEqualTo(302);

        String page = get("/fixed-costs").body();

        String scope = page.substring(page.indexOf("id=\"scope-private\""));
        assertThat(scope).contains("Still to come in " + DateText.monthName(java.time.YearMonth.from(today()))).contains("1 of 2 paid")
                .contains("<progress max=\"2\" value=\"1\"").contains("€10.00").contains("Per month: €110.00");
        assertThat(scope.indexOf("class=\"summary-number")).isLessThan(scope.indexOf("id=\"still-to-come-private\""));
        assertThat(scope.indexOf("id=\"still-to-come-private\"")).isLessThan(scope.indexOf("id=\"paid-private\""));
        assertThat(scope.substring(scope.indexOf("id=\"still-to-come-private\""), scope.indexOf("id=\"paid-private\""))).contains("fixed-cost-" + gym)
                .doesNotContain("fixed-cost-" + rent);
        assertThat(scope.substring(scope.indexOf("id=\"paid-private\""))).contains("fixed-cost-" + rent).contains("class=\"date-paid\"");
        assertThat(page).doesNotContain("need a decision").doesNotContain("id=\"decisions\"");
    }

    @Test
    void aMissingChargeIsADecisionCardWithMarkAsPaidSkipAndMore() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        jdbc.sql("update fixed_cost set created_at = ? where id = ?").params(today().minusDays(60) + "T10:00:00Z", id).update();
        deliverEnergy(account, today(), -999, "REF-OTHER");

        String page = get("/fixed-costs").body();

        String decisions = page.substring(page.indexOf("id=\"decisions\""), page.indexOf("id=\"scope-private\""));
        assertThat(decisions).contains("1 needs a decision").contains("class=\"decision-card\"").contains("Missing").contains("action=\"/fixed-costs/" + id + "/mark-paid\"")
                .contains("action=\"/fixed-costs/" + id + "/skip\"").contains(">Mark as paid<").contains("href=\"/fixed-costs/" + id + "\"")
                .contains(">More<").containsPattern("Skip [A-Z][a-z]+<").doesNotContain("name=\"from\"");
        assertThat(post("/fixed-costs/" + id + "/mark-paid", Map.of("month", today().minusDays(10).toString().substring(0, 7))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("id=\"decisions\"");
    }

    @Test
    void aPriceChangeIsADecisionCardWithUseAndKeep() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");
        deliverEnergy(account, today(), -15000, "REF-1");

        String page = get("/fixed-costs").body();

        String decisions = page.substring(page.indexOf("id=\"decisions\""), page.indexOf("id=\"scope-private\""));
        assertThat(decisions).contains("Price changed").contains(">Use €150.00<").contains(">Keep €100.00<")
                .contains("action=\"/fixed-costs/" + id + "/take-over-amount\"").contains("action=\"/fixed-costs/" + id + "/keep-amount\"");
        assertThat(post("/fixed-costs/" + id + "/keep-amount", Map.of("transaction", flagTransaction(decisions))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("id=\"decisions\"");
    }

    private static String flagTransaction(String html) {
        Matcher matcher = Pattern.compile("name=\"transaction\" value=\"(\\d+)\"").matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    @Test
    void theCostsPageHasTheFactsThisMonthEveryActionAndThePastMonths() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Map<String, String> gym = form("Example Gym", "private", "10,00", "monthly", today().toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");

        HttpResponse<String> response = get("/fixed-costs/" + id);
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("<h1>Example Gym</h1>").contains("id=\"facts\"").contains("Paid to").contains("id=\"past-months\"")
                .contains("href=\"/fixed-costs\"").doesNotContain("class=\"tabs\"");
        assertThat(page).contains("action=\"/fixed-costs/" + id + "/tick\"").contains("action=\"/fixed-costs/" + id + "/skip\"")
                .contains("href=\"/fixed-costs/" + id + "/match\"").contains("href=\"/fixed-costs/" + id + "/edit\"")
                .contains("action=\"/fixed-costs/" + id + "/pause\"").contains("action=\"/fixed-costs/" + id + "/end\"")
                .doesNotContain("/resume\"").doesNotContain("/untick\"").containsPattern("name=\"from\" value=\"page\"");
    }

    @Test
    void thePageOfAPaidPausedAndEndedCostOffersTheActionsThatFitIt() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().minusMonths(2).toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", form("Example Telecom", "private", "20,00", "monthly", today().minusMonths(2).toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", form("Example Insurance", "private", "30,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long gym = idOf("Example Gym");
        long telecom = idOf("Example Telecom");
        long insurance = idOf("Example Insurance");
        assertThat(post("/fixed-costs/" + gym + "/pause", Map.of()).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs/" + telecom + "/end", Map.of("endedOn", today().minusDays(1).toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs/" + insurance + "/tick", Map.of()).statusCode()).isEqualTo(302);

        String paused = get("/fixed-costs/" + gym).body();
        String ended = get("/fixed-costs/" + telecom).body();
        String paid = get("/fixed-costs/" + insurance).body();

        assertThat(paused).contains("action=\"/fixed-costs/" + gym + "/resume\"").doesNotContain("/pause\"");
        assertThat(ended).contains("action=\"/fixed-costs/" + telecom + "/resume\"").doesNotContain("/edit\"").doesNotContain("/end\"");
        assertThat(paid).contains("action=\"/fixed-costs/" + insurance + "/untick\"").doesNotContain("/tick\"");
        String list = get("/fixed-costs").body();
        assertThat(list).contains("Paused and ended (2)").contains("fixed-cost-" + gym).contains("fixed-cost-" + telecom).doesNotContain("fixed-costs-paused");
    }

    @Test
    void aPostFromThePageComesBackToThePageAndARefusalIsShownOnIt() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");

        HttpResponse<String> ticked = post("/fixed-costs/" + id + "/tick", Map.of("from", "page"));
        assertThat(ticked.statusCode()).isEqualTo(302);
        assertThat(ticked.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs/" + id);
        HttpResponse<String> listTick = post("/fixed-costs/" + id + "/untick", Map.of());
        assertThat(listTick.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs");

        HttpResponse<String> refused = post("/fixed-costs/" + id + "/skip", Map.of("from", "page", "month", "bad"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("<h1>Example Gym</h1>").contains("There is nothing to answer here any more");
        HttpResponse<String> refusedOnList = post("/fixed-costs/" + id + "/skip", Map.of("month", "bad"));
        assertThat(refusedOnList.statusCode()).isEqualTo(400);
        assertThat(refusedOnList.body()).contains("id=\"scope-private\"");
    }

    @Test
    void theEditAndPaymentFormsReturnToTheCostsPageAndTheNewFormToTheList() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        String page = "/fixed-costs/" + id;

        String edit = get(page + "/edit").body();
        assertThat(edit).contains("class=\"back-link\" href=\"" + page + "\"").contains("class=\"button\" href=\"" + page + "\"");
        String created = get("/fixed-costs/new").body();
        assertThat(created).contains("class=\"back-link\" href=\"/fixed-costs\"").contains("class=\"button\" href=\"/fixed-costs\"");

        HttpResponse<String> saved = post(page, form("Example Gym", "private", "12,00", "monthly", today().toString()));
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith(page);
        assertThat(post(page, form("Example Gym", "private", "x", "monthly", today().toString())).statusCode()).isEqualTo(400);
        assertThat(post(page + "/remove", Map.of()).headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs");

        assertThat(post("/fixed-costs", form("Example Energy", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long energy = idOf("Example Energy");
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(today(), null, -1000, "EUR", "Example Energy",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "REF-PICK", "raw REF-PICK")));
        long booked = jdbc.sql("select id from transactions where reference = 'REF-PICK'").query(Long.class).single();
        String picker = get("/fixed-costs/" + energy + "/match").body();
        assertThat(picker).contains("class=\"back-link\" href=\"/fixed-costs/" + energy + "\"").contains("class=\"button\" href=\"/fixed-costs/" + energy + "\"");
        HttpResponse<String> chosen = post("/fixed-costs/" + energy + "/match", Map.of("transaction", Long.toString(booked)));
        assertThat(chosen.statusCode()).isEqualTo(302);
        assertThat(chosen.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs/" + energy);

        assertThat(post("/fixed-costs/" + energy + "/pause", Map.of()).statusCode()).isEqualTo(302);
        HttpResponse<String> paused = get("/fixed-costs/" + energy + "/match");
        assertThat(paused.statusCode()).isEqualTo(400);
        assertThat(paused.body()).contains("<h1>Example Energy</h1>");
    }

    @Test
    void anUnknownCostIsNotFoundAndTheProposalsPageHasItsOwnRoute() throws Exception {
        assertThat(get("/fixed-costs/999999").statusCode()).isEqualTo(404);
        HttpResponse<String> empty = get("/fixed-costs/proposals");
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(empty.body()).contains("Nothing is proposed right now");
    }

    @Test
    void proposalsLiveOnTheirOwnPageAndTheListHasOneLineWithTheCount() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("id=\"proposals\"");
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long proposal = jdbc.sql("select id from fixed_cost_proposal").query(Long.class).single();

        String list = get("/fixed-costs").body();
        assertThat(list).contains("id=\"proposals\"").contains("href=\"/fixed-costs/proposals\"").contains("Found in your transactions (1)")
                .doesNotContain("Add as fixed cost");
        String page = get("/fixed-costs/proposals").body();
        assertThat(page).contains("Example Telecom").contains("Add as fixed cost").contains("action=\"/fixed-costs/proposals/" + proposal + "/reject\"");

        HttpResponse<String> rejected = post("/fixed-costs/proposals/" + proposal + "/reject", Map.of());
        assertThat(rejected.statusCode()).isEqualTo(302);
        assertThat(rejected.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs/proposals");
        long rejection = jdbc.sql("select id from fixed_cost_rejection").query(Long.class).single();
        assertThat(get("/fixed-costs").body()).contains("Hidden proposals");
        HttpResponse<String> undone = post("/fixed-costs/rejections/" + rejection + "/undo", Map.of());
        assertThat(undone.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs/proposals");
    }

    private void telecomCharges(long account, String reference) {
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, -2000, "EUR",
                    "Example Telecom", "NL80SHOP0000000102", "Fictional payment", TransactionStatus.BOOKED, reference + back,
                    "raw " + reference + back)));
        }
    }

    @Test
    void withNoFixedCostsTheListSaysWhatOneIsAndHasNoSummaryOrDecisions() throws Exception {
        String page = get("/fixed-costs").body();

        assertThat(page).contains("No fixed costs yet").contains("href=\"/fixed-costs/new\"").doesNotContain("summary-card").doesNotContain("id=\"decisions\"");
    }

    @Test
    void aTransferCostSaysSoOnTheListAndOnItsPage() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Map<String, String> jar = form("Savings jar", "private", "50,00", "monthly", today().toString());
        jar.put("transfer", "yes");
        assertThat(post("/fixed-costs", jar).statusCode()).isEqualTo(302);
        long id = idOf("Savings jar");

        assertThat(rowOf(get("/fixed-costs").body(), id)).contains("Transfer to your own account");
        assertThat(get("/fixed-costs/" + id).body()).contains("Transfer to your own account");
    }

    // ----- the To do tab answers them (issue #743)

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    @Test
    void theToDoTabShowsTheListsDecisionCardsAndEveryAnswerComesBackToIt() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long gymId = idOf("Example Gym");
        jdbc.sql("update fixed_cost set created_at = ? where id = ?").params(today().minusDays(60) + "T10:00:00Z", gymId).update();
        addEnergy();
        long energyId = idOf("Example Energy");
        deliverEnergy(account, today(), -15000, "REF-1");

        String tab = get("/review/fixed-costs").body();

        assertThat(tab).contains("2 need a look").contains("Missing").contains("Price changed").contains("action=\"/fixed-costs/" + gymId + "/mark-paid\"")
                .contains("action=\"/fixed-costs/" + gymId + "/skip\"").contains(">Mark as paid<").containsPattern("Skip [A-Z][a-z]+<")
                .contains(">Use €150.00<").contains(">Keep €100.00<").contains("action=\"/fixed-costs/" + energyId + "/take-over-amount\"")
                .contains("action=\"/fixed-costs/" + energyId + "/keep-amount\"").contains("href=\"/fixed-costs/" + gymId + "\"").contains(">More<")
                .doesNotContain("/end\"").doesNotContain("Open the fixed costs").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(tab.split("name=\"from\" value=\"todo\"").length - 1).as("every form of every card posts from=todo").isEqualTo(4);
        assertThat(tab.split("class=\"filled\"").length - 1).as("one filled button per card").isEqualTo(2);

        String month = today().minusDays(10).toString().substring(0, 7);
        HttpResponse<String> paid = post("/fixed-costs/" + gymId + "/mark-paid", Map.of("month", month, "from", "todo"));
        HttpResponse<String> kept = post("/fixed-costs/" + energyId + "/keep-amount", Map.of("transaction", flagTransaction(tab), "from", "todo"));

        assertThat(location(paid)).endsWith("/review/fixed-costs");
        assertThat(location(kept)).endsWith("/review/fixed-costs");
        assertThat(get("/review/fixed-costs").body()).contains("No fixed cost needs a look.").doesNotContain("decision-card");
    }

    @Test
    void everyOtherAnswerOfAFixedCostKeepsItsRedirect() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        String month = today().minusDays(10).toString().substring(0, 7);

        assertThat(location(post("/fixed-costs/" + id + "/skip", Map.of("month", month, "from", "page")))).endsWith("/fixed-costs/" + id);
        assertThat(location(post("/fixed-costs/" + id + "/unskip", Map.of("month", month)))).endsWith("/fixed-costs");
        assertThat(location(post("/fixed-costs/" + id + "/skip", Map.of("month", month, "from", "elsewhere")))).endsWith("/fixed-costs");
    }

    @Test
    void aRefusedAnswerFromTheToDoTabIsShownOnTheTab() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");

        HttpResponse<String> refused = post("/fixed-costs/" + id + "/mark-paid", Map.of("month", "1999-01", "from", "todo"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("class=\"todo-tab\"").contains("role=\"alert\"");

        HttpResponse<String> onTheList = post("/fixed-costs/" + id + "/mark-paid", Map.of("month", "1999-01"));
        assertThat(onTheList.statusCode()).isEqualTo(400);
        assertThat(onTheList.body()).doesNotContain("class=\"todo-tab\"");
        HttpResponse<String> onThePage = post("/fixed-costs/" + id + "/mark-paid", Map.of("month", "1999-01", "from", "page"));
        assertThat(onThePage.statusCode()).isEqualTo(400);
        assertThat(onThePage.body()).doesNotContain("class=\"todo-tab\"");
    }

    @Test
    void anUnknownFixedCostFromTheToDoTabIsStillNotFound() throws Exception {
        assertThat(post("/fixed-costs/999999/mark-paid", Map.of("month", "1999-01", "from", "todo")).statusCode()).isEqualTo(404);
    }

    // ----- the proposals as cards of the To do tab (issue #758)

    private long openProposal() {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        for (int back = 2; back >= 0; back--) {
            deliverEnergy(account, today().minusMonths(back), -10000, "REP-" + back);
        }
        proposals.detect();
        assertThat(proposals.proposals()).hasSize(1);
        return proposals.proposals().get(0).id();
    }

    private static String cardOf(String page) {
        int start = page.indexOf("class=\"decision-card fixed-cost-proposal\"");
        assertThat(start).as("a proposal card").isGreaterThan(-1);
        return page.substring(start, page.indexOf("</form>", start));
    }

    @Test
    void theToDoTabShowsAnOpenProposalAsACardAndNoCountLine() throws Exception {
        long id = openProposal();

        String tab = get("/review/fixed-costs").body();
        String card = cardOf(tab);

        assertThat(tab).contains("1 needs a look").doesNotContain("payment that repeats was found").contains("href=\"/fixed-costs/proposals\"");
        assertThat(card).contains("Example Energy").contains("100.00").contains("Possible fixed cost").contains("3 charges").doesNotContain("charges,").contains("the latest booked")
                .contains("href=\"/fixed-costs/new?proposal=" + id + "&amp;from=todo\"").contains("Add as fixed cost")
                .contains("action=\"/fixed-costs/proposals/" + id + "/reject\"").contains("name=\"from\" value=\"todo\"");
        assertThat(card.split("class=\"button filled\"").length - 1).as("one filled button").isEqualTo(1);
        assertThat(card).doesNotContain("class=\"filled\"");
    }

    @Test
    void theFlagCardsComeBeforeTheProposalCardsInOneGrid() throws Exception {
        Map<String, String> gymForm = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        gymForm.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gymForm).statusCode()).isEqualTo(302);
        long gym = idOf("Example Gym");
        jdbc.sql("update fixed_cost set created_at = ? where id = ?").params(today().minusDays(60) + "T10:00:00Z", gym).update();
        openProposal();
        assertThat(fixedCosts.flags()).isNotEmpty();

        String tab = get("/review/fixed-costs").body();

        assertThat(tab.split("class=\"decision-grid\"").length - 1).isEqualTo(1);
        assertThat(tab.indexOf("decision-" + gym)).isGreaterThan(-1).isLessThan(tab.indexOf("fixed-cost-proposal"));
    }

    @Test
    void theAddFormKeepsFromTodoAndItsLinksLeadBackToTheTab() throws Exception {
        long id = openProposal();

        String todo = get("/fixed-costs/new?proposal=" + id + "&from=todo").body();
        String plain = get("/fixed-costs/new?proposal=" + id).body();

        assertThat(todo).contains("name=\"from\" value=\"todo\"").contains("href=\"/review/fixed-costs\"").contains("action=\"/fixed-costs\"");
        assertThat(plain).doesNotContain("name=\"from\"").doesNotContain("/review/fixed-costs");
    }

    @Test
    void savingFromTheTabComesBackToTheTabAndStoresOnce() throws Exception {
        long id = openProposal();
        Map<String, String> fields = Map.of("name", "Example Energy", "scope", "private", "amount", "100.00", "rhythm", "monthly",
                "firstDue", today().withDayOfMonth(1).toString(), "counterparty", "Example Energy", "from", "todo");

        HttpResponse<String> saved = post("/fixed-costs", fields);

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/review/fixed-costs");
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Long.class).single()).isEqualTo(1L);
        assertThat(proposals.open(id)).isEmpty();
    }

    @Test
    void savingWithoutFromOrWithAnotherValueGoesToTheList() throws Exception {
        Map<String, String> base = Map.of("name", "Example Gym", "scope", "private", "amount", "20.00", "rhythm", "monthly",
                "firstDue", today().withDayOfMonth(1).toString());

        HttpResponse<String> plain = post("/fixed-costs", base);
        HttpResponse<String> other = post("/fixed-costs", Map.of("name", "Example Gym 2", "scope", "private", "amount", "20.00", "rhythm", "monthly",
                "firstDue", today().withDayOfMonth(1).toString(), "from", "elsewhere"));

        assertThat(plain.headers().firstValue("Location").orElse("")).endsWith("/fixed-costs");
        assertThat(plain.headers().firstValue("Location").orElse("")).doesNotContain("review");
        assertThat(other.headers().firstValue("Location").orElse("")).doesNotContain("review");
    }

    @Test
    void aRefusedSaveFromTheTabShowsTheFormAgainWithFromTodoKept() throws Exception {
        HttpResponse<String> refused = post("/fixed-costs", Map.of("name", "Example Energy", "scope", "private", "amount", "abc", "rhythm", "monthly",
                "firstDue", today().toString(), "from", "todo"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("value=\"Example Energy\"").contains("name=\"from\" value=\"todo\"").contains("href=\"/review/fixed-costs\"");
    }

    @Test
    void aStaleCardOpensARefusalThatStillLeadsBackToTheTab() throws Exception {
        HttpResponse<String> refused = get("/fixed-costs/new?proposal=999999&from=todo");

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("name=\"from\" value=\"todo\"").contains("href=\"/review/fixed-costs\"");
    }

    @Test
    void rejectingFromTheTabComesBackToTheTabAndTheCardIsGone() throws Exception {
        long id = openProposal();

        HttpResponse<String> rejected = post("/fixed-costs/proposals/" + id + "/reject", Map.of("from", "todo"));

        assertThat(rejected.statusCode()).isEqualTo(302);
        assertThat(rejected.headers().firstValue("Location").orElse("")).endsWith("/review/fixed-costs");
        String tab = get("/review/fixed-costs").body();
        assertThat(tab).doesNotContain("fixed-cost-proposal\"").contains("href=\"/fixed-costs/proposals\"");
    }

    @Test
    void rejectingWithoutFromComesBackToTheProposalsPage() throws Exception {
        long id = openProposal();

        HttpResponse<String> rejected = post("/fixed-costs/proposals/" + id + "/reject", Map.of());

        assertThat(rejected.headers().firstValue("Location").orElse("")).endsWith("/fixed-costs/proposals");
    }

    @Test
    void rejectingAProposalThatIsNotOpenIsRefusedOnTheProposalsPage() throws Exception {
        HttpResponse<String> refused = post("/fixed-costs/proposals/999999/reject", Map.of("from", "todo"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.headers().firstValue("Location")).isEmpty();
    }

    @Test
    void rejectingAProposalThatIsNotOpenFromTheTabIsShownOnTheTab() throws Exception {
        HttpResponse<String> refused = post("/fixed-costs/proposals/999999/reject", Map.of("from", "todo"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("class=\"todo-tab\"").contains("This proposal is no longer open").contains("No fixed cost needs a look.");
        HttpResponse<String> without = post("/fixed-costs/proposals/999999/reject", Map.of());
        assertThat(without.statusCode()).isEqualTo(400);
        assertThat(without.body()).doesNotContain("class=\"todo-tab\"");
    }

    @Test
    void theEditAndDebtFormsNeverCarryFrom() throws Exception {
        assertThat(post("/fixed-costs", form("Example Gym", "private", "20.00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long cost = idOf("Example Gym");


        String edit = get("/fixed-costs/" + cost + "/edit?from=todo").body();
        String debt = get("/fixed-costs/new?debt=999999&from=todo").body();

        assertThat(edit).doesNotContain("name=\"from\"");
        assertThat(debt).doesNotContain("name=\"from\"");
    }

    @Test
    void theQuietLinkShowsForRejectionsAloneButNoCardAndNotWhenNothingIsThere() throws Exception {
        assertThat(get("/review/fixed-costs").body()).doesNotContain("href=\"/fixed-costs/proposals\"");
        long id = openProposal();
        post("/fixed-costs/proposals/" + id + "/reject", Map.of());

        String tab = get("/review/fixed-costs").body();

        assertThat(tab).contains("href=\"/fixed-costs/proposals\"").doesNotContain("decision-card");
    }
}
