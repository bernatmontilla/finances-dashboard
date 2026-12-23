package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeProposalService;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
import finances.testing.StaleSign;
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
import java.time.YearMonth;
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
 * The income page through the real application on a temporary data folder (issue #118): the owner's journey from "no sources" to a month
 * with expected, received and other income, and the hand choices. Dates are built from today, so the test holds on any day. Fictional
 * data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IncomePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String SUBSIDY_IBAN = "NL10SHOP0000000101";
    private static final String CLIENT_IBAN = "NL53SHOP0000000103";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-income");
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
    IncomeService income;

    @Autowired
    IncomeProposalService proposals;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"private_expenses_state", "income_choice", "income_expected", "income_source", "business_paid_name", "fixed_cost_paid", "fixed_cost", "reservation",
                "after_tax_reserved", "after_tax_value", "after_tax_fetch", "sync_run", "bank_account", "bank_consent", "fixed_cost_proposal",
                "fixed_cost_rejection", "income_proposal", "income_rejection", "transaction_category", "transactions", "balance", "account"}) {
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

    private YearMonth thisMonth() {
        return YearMonth.from(today());
    }

    private long account() {
        return accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
    }

    private long pay(long account, LocalDate booked, long cents, String name, String iban, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(booked, null, cents, "EUR", name, iban, "Fictional payment",
                TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private static Map<String, String> source(String name, String kind, String amount, String rhythm, String firstDue) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("kind", kind);
        form.put("amount", amount);
        form.put("rhythm", rhythm);
        form.put("firstDue", firstDue);
        return form;
    }

    private long idOf(String name) {
        return jdbc.sql("select id from income_source where name = ?").param(name).query(Long.class).single();
    }

    // ----- the journey

    @Test
    void theOwnerAddsSourcesAndSeesExpectedReceivedAndOtherIncomeAndLinksByHand() throws Exception {
        long account = account();
        LocalDate first = thisMonth().atDay(1);

        HttpResponse<String> empty = get("/income");
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(empty.body()).contains("No income sources yet").contains("No other income this month.").contains("€0.00");

        Map<String, String> subsidy = source("Monthly subsidy", "repeating", "1.000,00", "monthly", first.toString());
        subsidy.put("iban", SUBSIDY_IBAN);
        subsidy.put("payer", "Example Client BV");
        assertThat(post("/income", subsidy).statusCode()).isEqualTo(302);
        assertThat(post("/income", source("Pay from Example Client BV", "irregular", "", "", "")).statusCode()).isEqualTo(302);
        long pay = idOf("Pay from Example Client BV");

        pay(account, first, 100000, "Example Client BV", SUBSIDY_IBAN, "REF-1");
        long payment = pay(account, first, 123456, "Example Client BV", CLIENT_IBAN, "REF-2");

        String page = get("/income").body();
        assertThat(page).contains("Monthly subsidy").contains("€1,000.00 every month").contains("expected €1,000.00")
                .contains("received €1,000.00").contains("as expected (€0.00)").contains("Pay from Example Client BV")
                .contains("comes in some months").contains("nothing expected");
        assertThat(page).as("the unlinked payment is other income and can be linked").contains("id=\"other-income\"").contains("+ €1,234.56")
                .contains("action=\"/income/transactions/" + payment + "/link\"");
        assertThat(page).contains("Expected").contains("All income");

        // An expected amount for the month; the difference follows.
        assertThat(post("/income/" + pay + "/expected", Map.of("month", thisMonth().toString(), "amount", "1.234,56")).statusCode())
                .isEqualTo(302);
        assertThat(get("/income").body()).contains("expected €1,234.56").contains("received €0.00").contains("↓ -€1,234.56 below");

        // Link the payment by hand: it counts for the source, which takes the payer; the difference closes.
        HttpResponse<String> linked = post("/income/transactions/" + payment + "/link",
                Map.of("view", thisMonth().toString(), "source", Long.toString(pay), "month", thisMonth().toString()));
        assertThat(linked.statusCode()).isEqualTo(302);
        assertThat(linked.headers().firstValue("Location").orElseThrow()).endsWith("/income?month=" + thisMonth());
        String after = get("/income").body();
        assertThat(after).contains("received €1,234.56").contains("as expected (€0.00)").contains("chosen by you").contains("No other income this month.");

        // Not income of this source: the payer would match, the owner's word wins; let the dashboard decide brings it back.
        assertThat(post("/income/transactions/" + payment + "/unlink", Map.of("view", thisMonth().toString())).statusCode()).isEqualTo(302);
        assertThat(get("/income").body()).contains("id=\"other-income\"").contains("action=\"/income/transactions/" + payment + "/decide\"");
        assertThat(post("/income/transactions/" + payment + "/decide", Map.of("view", thisMonth().toString())).statusCode()).isEqualTo(302);
        assertThat(get("/income").body()).contains("No other income this month.").contains("received €1,234.56");

        // Edit and remove.
        long id = idOf("Monthly subsidy");
        String edit = get("/income/" + id + "/edit").body();
        assertThat(edit).contains("value=\"Monthly subsidy\"").contains("value=\"1000.00\"").contains("value=\"" + SUBSIDY_IBAN + "\"")
                .contains("cannot be changed");
        assertThat(edit).as("the kind is sent once, as the hidden field, and is not a choice").containsOnlyOnce("name=\"kind\"").containsPattern("type=\"hidden\" name=\"kind\"");
        assertThat(post("/income/" + id + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/income").body()).doesNotContain("Monthly subsidy");
    }

    @Test
    void theMonthPageShowsItsNeighboursAndOnlyThatMonth() throws Exception {
        long account = account();
        income.create("Monthly allowance", finances.accounts.IncomeKind.REPEATING, Money.parse("100.00"), finances.money.Rhythm.MONTHLY,
                LocalDate.of(2026, 1, 10), null, null, SUBSIDY_IBAN);
        pay(account, LocalDate.of(2026, 3, 10), 10000, "Example Client BV", SUBSIDY_IBAN, "REF-MARCH");

        String march = get("/income?month=2026-03").body();
        assertThat(march).contains("Income in March 2026").contains("href=\"/income?month=2026-02\"").contains("href=\"/income?month=2026-04\"")
                .contains(DateText.shortDate(LocalDate.of(2026, 3, 10), today())).contains("received €100.00");
        String april = get("/income?month=2026-04").body();
        assertThat(april).contains("Totals for April 2026").contains("Income in April 2026").contains("expected €100.00").contains("received €0.00").doesNotContain(DateText.shortDate(LocalDate.of(2026, 3, 10), today()));
        assertThat(get("/income?month=2026-03").body()).as("the way back to this month").contains("This month");
    }

    @Test
    void aSourceWithNothingExpectedAndNothingReceivedShowsNoDifferenceAndItsEditFormNoRepeatingFields() throws Exception {
        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();

        String page = get("/income").body();
        assertThat(page).contains("nothing expected").contains("received €0.00").doesNotContain("as expected");

        String edit = get("/income/" + pay + "/edit").body();
        assertThat(edit).contains("Kind: Irregular").doesNotContain("id=\"amount\"").doesNotContain("id=\"rhythm\"").doesNotContain("id=\"firstDue\"")
                .contains("id=\"payer\"");
        assertThat(post("/income/" + pay, source("Pay renamed", "irregular", "", "", "")).statusCode()).isEqualTo(302);
        assertThat(income.get(pay).name()).isEqualTo("Pay renamed");
    }

    @Test
    void aCategorisedIncomingRowIsListedWithALinkFormAndLinkingItMakesItIncomeOfTheSource() throws Exception {
        long account = account();
        LocalDate booked = thisMonth().atDay(1);
        income.create("Monthly subsidy", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null);
        long refund = pay(account, booked, 1_234, "Corner Grocery", "NL10SHOP0000000103", "ref-cat-1");
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, (select id from category where name = 'Groceries'), "
                + "'2026-12-01T00:00:00Z')").param(refund).update();
        long source = income.sources().get(0).id();

        String before = get("/income").body();
        assertThat(before).contains("id=\"categorised-income\"").contains("Money in with a category (1)").contains("Corner Grocery")
                .contains("action=\"/income/transactions/" + refund + "/link\"").contains("€12.34").contains("they lower the spending of that category");
        assertThat(before).as("it is in no income figure: there is no other income").contains("No other income this month.");

        HttpResponse<String> linked = post("/income/transactions/" + refund + "/link", Map.of("view", thisMonth().toString(), "source", Long.toString(source),
                "month", thisMonth().toString()));

        assertThat(linked.statusCode()).isEqualTo(302);
        String after = get("/income").body();
        assertThat(after).doesNotContain("id=\"categorised-income\"").contains("received €12.34");
    }

    @Test
    void theOwnerPausesARepeatingSourceSeesItPausedAndResumesIt() throws Exception {
        LocalDate first = thisMonth().atDay(1);
        post("/income", source("Monthly allowance", "repeating", "100,00", "monthly", first.toString()));
        post("/income", source("Gifts", "irregular", "", "", ""));
        long allowance = idOf("Monthly allowance");
        long gifts = idOf("Gifts");
        String running = get("/income").body();
        assertThat(running).contains("expected €100.00").contains("action=\"/income/" + allowance + "/pause\"")
                .doesNotContain("action=\"/income/" + gifts + "/pause\"").doesNotContain("action=\"/income/" + allowance + "/resume\"");

        HttpResponse<String> paused = post("/income/" + allowance + "/pause", Map.of("view", thisMonth().toString()));

        assertThat(paused.statusCode()).isEqualTo(302);
        assertThat(paused.headers().firstValue("Location").orElseThrow()).endsWith("/income?month=" + thisMonth());
        String page = get("/income").body();
        assertThat(page).contains("Paused").contains("nothing is expected until you resume it").contains("action=\"/income/" + allowance + "/resume\"")
                .doesNotContain("action=\"/income/" + allowance + "/pause\"").doesNotContain("expected €100.00");
        assertThat(post("/income/" + allowance + "/pause", Map.of("view", thisMonth().toString())).body()).contains("already paused");
        assertThat(post("/income/" + gifts + "/pause", Map.of()).statusCode()).isEqualTo(400);

        assertThat(post("/income/" + allowance + "/resume", Map.of("view", thisMonth().toString())).statusCode()).isEqualTo(302);
        assertThat(get("/income").body()).contains("expected €100.00").doesNotContain("nothing is expected until you resume it");
        assertThat(post("/income/" + allowance + "/resume", Map.of()).body()).contains("is not paused");
        assertThat(post("/income/999999/pause", Map.of()).statusCode()).isEqualTo(404);
    }

    @Test
    void anUnreadableMonthShowsItsErrorAndNoTable() throws Exception {
        income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null);

        HttpResponse<String> response = get("/income?month=2026-13");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("This is not a month").doesNotContain("id=\"sources\"").doesNotContain("id=\"totals\"")
                .doesNotContain("Income in ");
        assertThat(get("/income?month=abc").statusCode()).isEqualTo(400);
        assertThat(get("/income?month=%2B12345-01").statusCode()).as("a year of five digits").isEqualTo(400);
        assertThat(get("/income?month=0000-01").statusCode()).isEqualTo(400);
        assertThat(get("/income?month=9999-12").statusCode()).as("the last month it can show").isEqualTo(400);
        long pay = income.sources().get(0).id();
        assertThat(post("/income/" + pay + "/expected", Map.of("month", "+12345-01", "amount", "5.00")).statusCode()).isEqualTo(400);
        assertThat(post("/income/transactions/1/decide", Map.of("view", "2026-13")).statusCode()).isEqualTo(400);
    }

    @Test
    void theNavigationShowsIncomeAndMarksTheCurrentPage() throws Exception {
        // Income is a tab of Plan (issue #723), not an entry of the menu.
        assertThat(get("/budgets").body()).contains("href=\"/income\"").contains(">Income<");

        String page = get("/income").body();
        assertThat(page).containsPattern("<a href=\"/income\" aria-current=\"page\">Income</a>");
        assertThat(get("/fixed-costs").body()).doesNotContainPattern("<a href=\"/income\" aria-current=\"page\"");
        // A form has no tabs (issue #723): it marks its group, Plan, in the menu.
        assertThat(get("/income/new").body()).containsPattern("aria-current=\"true\">Plan</a>").doesNotContain("aria-current=\"page\"");
    }

    @Test
    void aRefusedFormIsShownAgainFilledInWithStatus400() throws Exception {
        HttpResponse<String> blank = post("/income", source("  ", "irregular", "", "", ""));
        assertThat(blank.statusCode()).isEqualTo(400);
        assertThat(blank.body()).contains("Enter a name.");

        HttpResponse<String> repeatingWithoutAmount = post("/income", source("Subsidy", "repeating", "", "monthly", "2026-01-01"));
        assertThat(repeatingWithoutAmount.statusCode()).isEqualTo(400);
        assertThat(repeatingWithoutAmount.body()).contains("Enter the amount.").contains("value=\"Subsidy\"");

        HttpResponse<String> irregularWithAmount = post("/income", source("Pay", "irregular", "5.00", "", ""));
        assertThat(irregularWithAmount.statusCode()).isEqualTo(400);
        assertThat(irregularWithAmount.body()).contains("An irregular source has no amount");

        HttpResponse<String> unreadable = post("/income", source("Subsidy", "repeating", "ten euros", "monthly", "2026-01-01"));
        assertThat(unreadable.statusCode()).isEqualTo(400);
        assertThat(unreadable.body()).contains("value=\"ten euros\"");

        HttpResponse<String> badDate = post("/income", source("Subsidy", "repeating", "10.00", "monthly", "tomorrow"));
        assertThat(badDate.statusCode()).isEqualTo(400);
        assertThat(badDate.body()).contains("This is not a date.");

        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        HttpResponse<String> kindChange = post("/income/" + pay, source("Pay", "repeating", "5.00", "monthly", "2026-01-01"));
        assertThat(kindChange.statusCode()).isEqualTo(400);
        assertThat(kindChange.body()).contains("cannot be changed");

        HttpResponse<String> zeroExpected = post("/income/" + pay + "/expected", Map.of("month", thisMonth().toString(), "amount", "0"));
        assertThat(zeroExpected.statusCode()).isEqualTo(400);
        assertThat(zeroExpected.body()).contains("The amount must be more than zero.").contains("Income in " + finances.testing.ShownDates.month(thisMonth()));
        assertThat(get("/income/9999/edit").statusCode()).isEqualTo(404);
        assertThat(income.sources()).extracting(s -> s.name()).containsExactly("Pay");
    }

    @Test
    void aHandLinkOutsideTheNeighbouringMonthsIsRefusedOnThePage() throws Exception {
        long account = account();
        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        long payment = pay(account, thisMonth().atDay(1), 500, "Example Client BV", CLIENT_IBAN, "REF-FAR");

        HttpResponse<String> response = post("/income/transactions/" + payment + "/link",
                Map.of("view", thisMonth().toString(), "source", Long.toString(pay), "month", thisMonth().plusMonths(3).toString()));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("its own month, the one before or the one after");
    }

    @Test
    void theAgeShowsAndIsMarkedStaleWhenAPrivateAccountIsStale() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(account, Money.eur(1000), today().minusDays(90));

        String page = get("/income").body();
        assertThat(page).contains("Received income is read from transactions").contains("No transactions delivered yet").doesNotContain(StaleSign.SIGN)
                .doesNotContain("not updated for 90 days"); // issue #703: an account that holds no transaction does not decide the age

        pay(account, today(), 1000, "Example Client BV", CLIENT_IBAN, "REF-AGE");
        String withDelivery = get("/income").body();
        assertThat(withDelivery).containsPattern("Read from transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>").contains("only as current as the latest delivery")
                .contains(StaleSign.SIGN);
        assertThat(totals(withDelivery)).as("the age line is inside the card").contains(StaleSign.SIGN);
    }

    // ----- "Paid by the business", the built-in source of the private expenses (issue #296)

    /** One private expense of the business, stored as the bookkeeping account holds it (spending is negative), booked on the first of this month. */
    private void businessExpense(long cents, String reference) {
        long account = accounts.ensureBookkeepingAccount().id();
        transactions.deliverFromBookkeeping(account, List.of(new DeliveredTransaction(thisMonth().atDay(1), null, -cents, "EUR", "Corner Grocery", null,
                "Fictional purchase", TransactionStatus.BOOKED, reference, "raw " + reference)), thisMonth().atDay(1), Removal.GUARDED);
        income.ensureBusinessPaidSource();
    }

    private void appliedAsOf(java.time.Instant moment) {
        jdbc.sql("insert into private_expenses_state (id, applied_as_of) values (1, ?) on conflict (id) do update set applied_as_of = excluded.applied_as_of")
                .param(moment.toString()).update();
    }

    @Test
    void theBuiltInSourceShowsWhatTheBusinessPaidWithItsNoteNoEditLinkAndIsNotOfferedAsALinkTarget() throws Exception {
        long account = account();
        assertThat(post("/income", source("Monthly subsidy", "repeating", "1.000,00", "monthly", thisMonth().atDay(1).toString())).statusCode()).isEqualTo(302);
        pay(account, thisMonth().atDay(1), 2500, "Example Client BV", CLIENT_IBAN, "REF-1");
        businessExpense(1234, "exp-1");
        long paid = idOf("Paid by the business");
        long subsidy = idOf("Monthly subsidy");

        String page = get("/income").body();

        assertThat(page).contains("id=\"income-source-" + paid + "\"").contains("Paid by the business").contains("received €12.34")
                .contains("Private expenses the business paid for you");
        assertThat(page).doesNotContain("/income/" + paid + "/edit").contains("/income/" + subsidy + "/edit");
        assertThat(page).doesNotContain("<option value=\"" + paid + "\"").contains("<option value=\"" + subsidy + "\"");
        assertThat(page).as("an expense has no unlink or decide action").doesNotContain("/unlink").contains("action=\"/income/transactions/");
        assertThat(get("/income/" + paid + "/edit").statusCode()).as("nothing to edit: back to the income page").isEqualTo(302);
        HttpResponse<String> edited = post("/income/" + paid, source("Another name", "irregular", "", "", ""));
        assertThat(edited.statusCode()).isEqualTo(400);
        assertThat(edited.body()).contains("kept by the dashboard");
        assertThat(idOf("Paid by the business")).isEqualTo(paid);
    }

    @Test
    void theBuiltInSourceIsRenamedOnItsOwnPageAndOnlyItOffersARenameLink() throws Exception {
        account();
        assertThat(post("/income", source("Monthly subsidy", "irregular", "", "", "")).statusCode()).isEqualTo(302);
        businessExpense(1234, "exp-1");
        long paid = idOf("Paid by the business");
        long subsidy = idOf("Monthly subsidy");
        income.setExpected(paid, thisMonth(), Money.parse("200.00"));

        String before = get("/income").body();
        assertThat(before).contains("/income/" + paid + "/rename").doesNotContain("/income/" + subsidy + "/rename")
                .doesNotContain("/income/" + paid + "/edit");
        HttpResponse<String> form = get("/income/" + paid + "/rename");
        assertThat(form.statusCode()).isEqualTo(200);
        assertThat(form.body()).contains("Rename the income source").contains("value=\"Paid by the business\"");

        HttpResponse<String> renamed = post("/income/" + paid + "/rename", Map.of("name", "Company card"));

        assertThat(renamed.statusCode()).isEqualTo(302);
        assertThat(renamed.headers().firstValue("Location").orElseThrow()).endsWith("/income");
        String page = get("/income").body();
        assertThat(page).contains("Company card").doesNotContain("Paid by the business").contains("received €12.34");
        assertThat(income.expectedOf(paid, thisMonth())).contains(Money.parse("200.00"));
        assertThat(get("/income/" + paid + "/edit").statusCode()).as("still nothing to edit").isEqualTo(302);
    }

    @Test
    void aRefusedRenameShowsTheFormAgainFilledInWithStatus400AndAnOrdinarySourceIsSentToItsEditPage() throws Exception {
        account();
        assertThat(post("/income", source("Monthly subsidy", "irregular", "", "", "")).statusCode()).isEqualTo(302);
        businessExpense(1234, "exp-1");
        long paid = idOf("Paid by the business");
        long subsidy = idOf("Monthly subsidy");

        HttpResponse<String> blank = post("/income/" + paid + "/rename", Map.of("name", "   "));

        assertThat(blank.statusCode()).isEqualTo(400);
        assertThat(blank.body()).contains("Enter a name.").contains("Rename the income source");
        FieldErrorsPagesTest.assertNamesField(blank, "name");
        assertThat(blank.body()).contains("aria-describedby=\"name-hint name-error\"");
        assertThat(get("/income/" + paid + "/rename").body()).doesNotContain("aria-invalid").doesNotContain("field-error");
        HttpResponse<String> tooLong = post("/income/" + paid + "/rename", Map.of("name", "x".repeat(101)));
        assertThat(tooLong.statusCode()).isEqualTo(400);
        assertThat(tooLong.body()).contains("The name is too long");
        FieldErrorsPagesTest.assertNamesField(tooLong, "name");
        assertThat(income.get(paid).name()).isEqualTo("Paid by the business");
        assertThat(get("/income/" + subsidy + "/rename").statusCode()).isEqualTo(302);
        assertThat(get("/income/" + subsidy + "/rename").headers().firstValue("Location").orElseThrow()).endsWith("/income/" + subsidy + "/edit");
        HttpResponse<String> ordinary = post("/income/" + subsidy + "/rename", Map.of("name", "Another name"));
        assertThat(ordinary.statusCode()).isEqualTo(302);
        assertThat(ordinary.headers().firstValue("Location").orElseThrow()).endsWith("/income/" + subsidy + "/edit");
        assertThat(income.get(subsidy).name()).isEqualTo("Monthly subsidy");
        assertThat(get("/income/999999/rename").statusCode()).isEqualTo(404);
        assertThat(post("/income/999999/rename", Map.of("name", "Another name")).statusCode()).isEqualTo(404);
    }

    @Test
    void removingTheBuiltInSourceWhileExpensesAreStoredShowsThePageAgainWithStatus400AndKeepsIt() throws Exception {
        account();
        businessExpense(1234, "exp-1");
        long paid = idOf("Paid by the business");
        income.setExpected(paid, thisMonth(), Money.parse("200.00"));

        HttpResponse<String> refused = post("/income/" + paid + "/remove", Map.of());

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("cannot be removed while private expenses are stored").contains("Paid by the business").contains("received €12.34");
        assertThat(idOf("Paid by the business")).isEqualTo(paid);
        assertThat(income.expectedOf(paid, thisMonth())).isPresent();
    }

    @Test
    void whenThePrivateExpensesSourceIsStaleTheIncomePageMarksTheFiguresStale() throws Exception {
        account();
        businessExpense(1234, "exp-1");
        appliedAsOf(java.time.Instant.now(clock));
        assertThat(get("/income").body()).as("fresh").doesNotContain(StaleSign.SIGN);

        appliedAsOf(java.time.Instant.now(clock).minus(java.time.Duration.ofDays(400)));

        assertThat(get("/income").body()).as("old").contains(StaleSign.SIGN);
    }

    // ----- the new style (issue #313)

    /** The list item of one source, by its id. */
    private static String sourceRow(String page, long id) {
        int start = page.indexOf("id=\"income-source-" + id + "\"");
        assertThat(start).as("a row for source " + id).isGreaterThanOrEqualTo(0);
        int next = page.indexOf("id=\"income-source-", start + 1);
        return page.substring(start, next < 0 ? page.indexOf("</section>", start) : next);
    }

    @Test
    void aSourceThatReceivedHalfShowsABarWithTheWordsAndTheBelowSentenceAndItsActionsAreFolded() throws Exception {
        long account = account();
        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        income.setExpected(pay, thisMonth(), Money.parse("100.00"));
        long payment = pay(account, thisMonth().atDay(1), 5000, "Example Client BV", CLIENT_IBAN, "REF-HALF");
        assertThat(post("/income/transactions/" + payment + "/link", Map.of("view", thisMonth().toString(), "source", Long.toString(pay), "month",
                thisMonth().toString())).statusCode()).isEqualTo(302);

        String row = sourceRow(get("/income").body(), pay);

        assertThat(row).contains("class=\"progress-bar received\"").contains("aria-hidden=\"true\"").contains("width=\"50%\"").contains("expected €100.00")
                .contains("received €50.00").contains("↓ -€50.00 below what was expected");
        assertThat(row).containsPattern("<details class=\"details income-menu\"[^>]*>\\s*<summary>Details and changes</summary>");
        String menu = row.substring(row.indexOf("income-menu"));
        assertThat(menu).contains("action=\"/income/" + pay + "/expected\"").contains("name=\"month\"").contains("name=\"amount\"")
                .contains("action=\"/income/transactions/" + payment + "/unlink\"").contains("href=\"/income/" + pay + "/edit\"");
    }

    @Test
    void aSourceWithNothingExpectedHasNoBarAndOneThatReceivedMoreThanExpectedHasAFullBar() throws Exception {
        long account = account();
        long none = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        long more = income.create("Bonus", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        income.setExpected(more, thisMonth(), Money.parse("100.00"));
        long payment = pay(account, thisMonth().atDay(1), 25000, "Example Client BV", CLIENT_IBAN, "REF-MORE");
        assertThat(post("/income/transactions/" + payment + "/link", Map.of("view", thisMonth().toString(), "source", Long.toString(more), "month",
                thisMonth().toString())).statusCode()).isEqualTo(302);

        String page = get("/income").body();

        assertThat(sourceRow(page, none)).doesNotContain("progress-bar").contains("nothing expected");
        assertThat(sourceRow(page, more)).contains("width=\"100%\"").contains("↑ €150.00 above what was expected");
    }

    @Test
    void otherIncomeIsAFoldedListWithItsCountAndTotalAndKeepsTheLinkAndDecideForms() throws Exception {
        long account = account();
        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        assertThat(get("/income").body()).contains("<details id=\"other-income\"").contains("No other income this month.");
        long payment = pay(account, thisMonth().atDay(1), 123456, "Example Client BV", CLIENT_IBAN, "REF-OTHER");
        assertThat(post("/income/transactions/" + payment + "/link", Map.of("view", thisMonth().toString(), "source", Long.toString(pay), "month",
                thisMonth().toString())).statusCode()).isEqualTo(302);
        assertThat(post("/income/transactions/" + payment + "/unlink", Map.of("view", thisMonth().toString())).statusCode()).isEqualTo(302);

        String page = get("/income").body();
        String other = page.substring(page.indexOf("<details id=\"other-income\""));

        assertThat(other).contains("<summary>Other income (1): €1,234.56</summary>").contains("action=\"/income/transactions/" + payment + "/link\"")
                .contains("name=\"source\"").contains("name=\"month\"").contains("name=\"view\"").contains("action=\"/income/transactions/" + payment + "/decide\"");
        assertThat(page).doesNotContain("<section id=\"other-income\"");
    }

    @Test
    void theIntroIsBehindDetailsAndTheTotalsAreASummaryCardWithTheAgeLineInside() throws Exception {
        income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null);

        String page = get("/income").body();

        assertThat(page).doesNotContain("class=\"page-help\"").doesNotContain("<details class=\"help\">");
        assertThat(page).containsPattern("<details class=\"details income-help\">\\s*<summary>Details</summary>\\s*<p>Where your private income comes from");
        assertThat(page.split("Where your private income comes from", -1)).hasSize(2);
        assertThat(page.split("Incoming money that is linked to no source", -1)).hasSize(2);
        assertThat(page.indexOf("id=\"other-income\"")).isLessThan(page.indexOf("income-help"));
        assertThat(page).containsPattern("<a class=\"button filled\" href=\"/income/new\"");
        assertThat(page.split("class=\"button filled\"", -1)).hasSize(2);
        assertThat(page.indexOf("class=\"page-head\"")).isLessThan(page.indexOf("/income/new"));
        assertThat(page).doesNotContain("<p class=\"actions\">\n        <a class=\"button\"");
        assertThat(page).containsPattern("<section id=\"totals\" class=\"card summary-card\">");
        assertThat(page).containsPattern("<p class=\"summary-number amount\">[^<]*</p>").contains("expected</span>");
        assertThat(page).contains("Other income").contains("All income");
        assertThat(page.indexOf("rel=\"prev\"")).isLessThan(page.indexOf("id=\"totals\""));
        assertThat(page.indexOf("id=\"totals\"")).isLessThan(page.indexOf("id=\"sources\""));
        assertThat(page).doesNotContain("style=");
    }

    @Test
    void anInvalidMonthShowsItsErrorWithNoCardAndNoSources() throws Exception {
        HttpResponse<String> response = get("/income?month=nope");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("This is not a month").doesNotContain("id=\"totals\"").doesNotContain("id=\"sources\"");
    }

    @Test
    void aRefusedExpectedAmountOpensTheMenuOfAnIrregularSourceSoTheFormIsNeverHidden() throws Exception {
        long pay = income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        assertThat(sourceRow(get("/income").body(), pay)).doesNotContain("income-menu\" open");

        HttpResponse<String> refused = post("/income/" + pay + "/expected", Map.of("month", thisMonth().toString(), "amount", "0"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(sourceRow(refused.body(), pay)).containsPattern("income-menu\"[^>]* open");
    }

    // ----- proposals (issue #167)

    /** Three monthly payments of Example Client BV (an IBAN) ending today: a monthly proposal after detection. */
    private void clientPayments(long account) {
        for (int back = 2; back >= 0; back--) {
            pay(account, today().minusMonths(back), 100000, "Example Client BV", CLIENT_IBAN, "CLI-" + back);
        }
    }

    private long proposalId() {
        return jdbc.sql("select id from income_proposal").query(Long.class).single();
    }

    @Test
    void aProposalIsShownWithItsAgeAndChangesNoFigureUntilTheOwnerAddsIt() throws Exception {
        long account = account();
        income.create("Pay", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, null, null);
        String before = get("/income").body();
        clientPayments(account);
        String withPayments = get("/income").body();

        proposals.detect();

        String month = get("/income").body();
        assertThat(month).contains("id=\"proposals\"").contains("href=\"/income/proposals\"").contains("Found in your transactions (1)")
                .doesNotContain("Add as income source").doesNotContain("Not an income source").doesNotContain("proposal-charges")
                .doesNotContain("id=\"rejections\"");
        String page = get("/income/proposals").body();
        assertThat(page).contains("Found in your transactions (1)").contains("Example Client BV").contains("€1,000.00").contains("every month")
                .contains("3 payments").contains("the latest booked " + DateText.longDate(today())).contains("Add as income source").contains("Not an income source")
                .contains("id=\"proposals\"");
        assertThat(page).as("the add action of a proposal row is outlined, never filled (#848)").doesNotContain("filled")
                .contains("class=\"button outlined\" href=\"/income/new?proposal=" + proposalId() + "&amp;from=proposals\"");
        assertThat(before).doesNotContain("Found in your transactions");
        assertThat(totals(month)).as("a proposal changes no figure").isEqualTo(totals(withPayments));
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(1);
        assertThat(page).doesNotContain("style=").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(month).doesNotContain("style=");
    }

    @Test
    void twoProposalsHaveNoFilledButtonOnThePage() throws Exception {
        long account = account();
        clientPayments(account);
        for (int back = 2; back >= 0; back--) {
            pay(account, today().minusMonths(back), 50000, "Example Insurance", "NL10SHOP0000000101", "LAN-" + back);
        }
        proposals.detect();

        String page = get("/income/proposals").body();
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isEqualTo(2);
        assertThat(page).doesNotContain("filled");
        assertThat(page.split("class=\"button outlined\" href=\"/income/new\\?proposal=").length - 1).isEqualTo(2);
    }

    @Test
    void theMonthPageHasNoProposalLineWithNothingProposedAndAQuietOneWithOnlyHiddenOnes() throws Exception {
        assertThat(get("/income").body()).doesNotContain("id=\"proposals\"");
        assertThat(get("/review/income").body()).doesNotContain("href=\"/income/proposals\"");
        HttpResponse<String> empty = get("/income/proposals");
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(empty.body()).contains("Nothing is proposed right now").doesNotContain("id=\"proposals\"").doesNotContain("id=\"rejections\"");

        clientPayments(account());
        proposals.detect();
        assertThat(post("/income/proposals/" + proposalId() + "/reject", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/income").body()).contains("class=\"proposals-line muted\"").contains("Hidden proposals").doesNotContain("Found in your transactions");
        assertThat(get("/income/proposals").body()).doesNotContain("Nothing is proposed right now").contains("id=\"rejections\"");
        assertThat(get("/review/income").body()).contains("No possible income source waits for you.").contains("href=\"/income/proposals\"");
    }

    @Test
    void theProposalsPageStoresNothing() throws Exception {
        clientPayments(account());
        proposals.detect();
        int sources = jdbc.sql("select count(*) from income_source").query(Integer.class).single();
        int rejections = jdbc.sql("select count(*) from income_rejection").query(Integer.class).single();

        get("/income/proposals");

        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(sources);
        assertThat(jdbc.sql("select count(*) from income_rejection").query(Integer.class).single()).isEqualTo(rejections);
    }

    @Test
    void openIncomeProposalsAreCountedOnTheOverviewsNeedsYouLineAndLinkToThem() throws Exception {
        long account = account();
        clientPayments(account);
        assertThat(get("/").body()).doesNotContain("id=\"income-proposals\"");

        proposals.detect();

        String page = get("/").body();
        assertThat(page).contains("id=\"income-proposals\"").contains("1 possible income source to look at").contains("href=\"/review/income\"");
        assertThat(page).as("a count of rows has no figure and no age").doesNotContain("Nothing needs you");

        assertThat(post("/income/proposals/" + proposalId() + "/reject", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).as("a rejected proposal is no longer counted").doesNotContain("id=\"income-proposals\"");
    }

    private static String totals(String page) {
        return page.split("id=\"totals\"")[1].split("</section>")[0];
    }

    @Test
    void aProposalListsItsPaymentsInACollapsedDetails() throws Exception {
        assertThat(get("/income").body()).doesNotContain("proposal-charges");
        clientPayments(account());
        proposals.detect();

        String page = get("/income/proposals").body();

        assertThat(page).contains("<details class=\"proposal-charges\">").contains("The payments").contains(DateText.shortDate(today(), today()))
                .contains(DateText.shortDate(today().minusMonths(2), today())).contains("Everyday");
        assertThat(page.split("class=\"proposal-charges\"")[1].split("</details>")[0].split("<li").length - 1).isEqualTo(3);
    }

    @Test
    void confirmingAProposalFillsTheAddFormInAndPostingItMakesTheSourceAndHidesTheProposal() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        String filled = get("/income/new?proposal=" + id).body();
        assertThat(filled).containsPattern("name=\"name\"[^>]*value=\"Example Client BV\"").containsPattern("name=\"amount\"[^>]*value=\"1000.00\"")
                .containsPattern("name=\"firstDue\"[^>]*value=\"" + today() + "\"").containsPattern("name=\"iban\"[^>]*value=\"" + CLIENT_IBAN + "\"")
                .containsPattern("name=\"payer\"[^>]*value=\"Example Client BV\"").containsPattern("value=\"monthly\"\\s+selected");

        Map<String, String> create = source("Example Client BV", "repeating", "1000.00", "monthly", today().toString());
        create.put("payer", "Example Client BV");
        create.put("iban", CLIENT_IBAN);
        assertThat(post("/income", create).statusCode()).isEqualTo(302);

        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(1);
        String page = get("/income").body();
        assertThat(page).doesNotContain("Found in your transactions").contains("received €1,000.00");
    }

    @Test
    void aProposalThatIsNotOpenGivesTheEmptyFormWithStatus400AndTheMessage() throws Exception {
        HttpResponse<String> response = get("/income/new?proposal=999");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("This proposal is no longer open").containsPattern("name=\"name\"[^>]*value=\"\"");
    }

    @Test
    void rejectingAProposalHidesItListsTheRejectionFoldedAndUndoBringsTheProposalBack() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        HttpResponse<String> rejectedNow = post("/income/proposals/" + id + "/reject", Map.of());
        assertThat(rejectedNow.statusCode()).isEqualTo(302);
        assertThat(location(rejectedNow)).endsWith("/income/proposals");

        String page = get("/income/proposals").body();
        assertThat(page).doesNotContain("Found in your transactions (").contains("Not income sources (1)").contains("Example Client BV")
                .contains("<details id=\"rejections\">");
        long rejection = jdbc.sql("select id from income_rejection").query(Long.class).single();
        HttpResponse<String> undone = post("/income/rejections/" + rejection + "/undo", Map.of());
        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(location(undone)).endsWith("/income/proposals");

        String back = get("/income/proposals").body();
        assertThat(back).contains("Found in your transactions (1)").doesNotContain("Not income sources");
        assertThat(jdbc.sql("select count(*) from income_rejection").query(Integer.class).single()).isZero();
    }

    @Test
    void undoingARejectionThatDoesNotExistAndRejectingAClosedProposalGiveStatus400() throws Exception {
        HttpResponse<String> undo = post("/income/rejections/999/undo", Map.of());
        HttpResponse<String> reject = post("/income/proposals/999/reject", Map.of());

        assertThat(undo.statusCode()).isEqualTo(400);
        assertThat(undo.body()).contains("This rejection does not exist any more").contains("<h1>Found in your transactions</h1>");
        assertThat(reject.statusCode()).isEqualTo(400);
        assertThat(reject.body()).contains("This proposal is no longer open").contains("<h1>Found in your transactions</h1>");
    }

    @Test
    void rejectingAClosedProposalFromTheToDoTabIsShownOnTheTab() throws Exception {
        HttpResponse<String> refused = post("/income/proposals/999/reject", Map.of("from", "todo"));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("class=\"todo-tab\"").contains("This proposal is no longer open").contains("No possible income source waits for you.");
        assertThat(post("/income/proposals/999/reject", Map.of("from", "elsewhere")).body()).doesNotContain("class=\"todo-tab\"");
    }

    // ----- irregular proposals (issue #530)

    /** Payments of 12.34, 1,234.56 and 100.00 in the last three months, on no rhythm: an irregular proposal of about 100.00 a month. */
    private void irregularClientPayments(long account) {
        pay(account, today().minusMonths(2), 1234, "Example Client BV", CLIENT_IBAN, "IRR-2");
        pay(account, today().minusMonths(1), 123456, "Example Client BV", CLIENT_IBAN, "IRR-1");
        pay(account, today(), 10000, "Example Client BV", CLIENT_IBAN, "IRR-0");
    }

    @Test
    void anIrregularProposalIsListedWithItsTypicalMonthItsMonthCountAndItsAge() throws Exception {
        irregularClientPayments(account());

        proposals.detect();

        String page = get("/income/proposals").body();
        assertThat(page).contains("Found in your transactions (1)").contains("Example Client BV").contains("about €100.00 a month")
                .contains("irregular").contains("Paid in 3 of the last 12 months").contains("3 payments")
                .contains("the latest booked " + DateText.longDate(today())).contains("Add as income source").contains("Not an income source")
                .doesNotContain("every month");
        assertThat(page).doesNotContain("style=");
    }

    @Test
    void addingAnIrregularProposalFillsTheFormWithTheKindThePayerAndTheExpectedAmountAndPostingItShowsExpectedAgainstReceived() throws Exception {
        irregularClientPayments(account());
        proposals.detect();
        long id = proposalId();

        String filled = get("/income/new?proposal=" + id).body();
        assertThat(filled).containsPattern("value=\"irregular\"[^>]*checked").containsPattern("name=\"name\"[^>]*value=\"Example Client BV\"")
                .containsPattern("name=\"iban\"[^>]*value=\"" + CLIENT_IBAN + "\"").containsPattern("name=\"expected\"[^>]*value=\"100.00\"")
                .containsPattern("name=\"expectedMonth\"[^>]*value=\"" + thisMonth() + "\"").contains("Expected in " + finances.testing.ShownDates.month(thisMonth()));
        assertThat(filled).containsPattern("name=\"amount\"[^>]*value=\"\"");
        // "How often" is "Does not repeat": an irregular source takes no rhythm, so the form as it opens can be saved.
        assertThat(filled).containsPattern("value=\"\"\\s+selected").doesNotContainPattern("value=\"monthly\"\\s+selected");

        Map<String, String> create = source("Example Client BV", "irregular", "", "", "");
        create.put("payer", "Example Client BV");
        create.put("iban", CLIENT_IBAN);
        create.put("expected", "100.00");
        create.put("expectedMonth", thisMonth().toString());
        assertThat(post("/income", create).statusCode()).isEqualTo(302);

        String page = get("/income").body();
        assertThat(page).doesNotContain("Found in your transactions").contains("expected €100.00").contains("received €100.00");
        assertThat(jdbc.sql("select count(*) from income_expected").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anExpectedAmountForARepeatingSourceOrABadOneIsRefusedAndStoresNothing() throws Exception {
        Map<String, String> repeating = source("Contract", "repeating", "100.00", "monthly", today().toString());
        repeating.put("expected", "10.00");
        repeating.put("expectedMonth", thisMonth().toString());
        HttpResponse<String> refusedRepeating = post("/income", repeating);

        Map<String, String> zero = source("Extras", "irregular", "", "", "");
        zero.put("expected", "0");
        zero.put("expectedMonth", thisMonth().toString());
        HttpResponse<String> refusedZero = post("/income", zero);

        assertThat(refusedRepeating.statusCode()).isEqualTo(400);
        assertThat(refusedRepeating.body()).contains("Only an irregular source takes an expected amount per month")
                .containsPattern("name=\"expected\"[^>]*value=\"10.00\"");
        assertThat(refusedZero.statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from income_expected").query(Integer.class).single()).isZero();
    }

    @Test
    void anIrregularProposalCanBeRejectedAndTakenBackAndCountsOnTheOverview() throws Exception {
        irregularClientPayments(account());
        proposals.detect();
        long id = proposalId();
        assertThat(get("/").body()).contains("1 possible income source to look at");

        assertThat(post("/income/proposals/" + id + "/reject", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/income/proposals").body()).doesNotContain("Found in your transactions (").contains("Not income sources (1)");
        assertThat(get("/").body()).doesNotContain("id=\"income-proposals\"");

        long rejection = jdbc.sql("select id from income_rejection").query(Long.class).single();
        assertThat(post("/income/rejections/" + rejection + "/undo", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/income/proposals").body()).contains("Found in your transactions (1)").contains("about €100.00 a month");
    }

    // ----- the To do tab answers them (issue #743)

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    @Test
    void theToDoTabShowsEachProposalAsACardWithTheAgeAndItsTwoAnswers() throws Exception {
        long account = account();
        clientPayments(account);
        for (int back = 2; back >= 0; back--) {
            long cents = new long[] {1234, 123456, 10000}[2 - back];
            pay(account, today().minusMonths(back), cents, "Example Telecom", "NL80SHOP0000000102", "IRR-" + back);
        }
        proposals.detect();
        assertThat(proposals.proposals()).hasSize(2);

        String tab = get("/review/income").body();

        assertThat(tab).contains("2 possible income sources to look at").contains("Example Client BV").contains("€1,000.00").contains("monthly")
                .contains("Example Telecom").contains("about €100.00 a month").contains("irregular").contains("3 payments").contains("the latest booked " + DateText.longDate(today()))
                .contains("Not an income source").doesNotContain("Look at the possible income").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(tab.split("class=\"decision-card income-proposal\"").length - 1).isEqualTo(2);
        assertThat(tab.split("href=\"/income/new\\?proposal=\\d+&amp;from=todo\"").length - 1).as("Add as income source leads to the form with from=todo").isEqualTo(2);
        assertThat(tab.split("name=\"from\" value=\"todo\"").length - 1).isEqualTo(2);
        assertThat(tab.split("class=\"button filled\"").length - 1).as("one filled action per card").isEqualTo(2);
        assertThat(tab).contains("href=\"/income/proposals\"");
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).as("a GET stores nothing").isZero();
    }

    @Test
    void rejectingFromTheToDoTabComesBackToItAndTheProposalIsGone() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        HttpResponse<String> other = post("/income/proposals/" + id + "/reject", Map.of("from", "elsewhere"));
        assertThat(location(other)).endsWith("/income/proposals");
        post("/income/rejections/" + jdbc.sql("select id from income_rejection").query(Long.class).single() + "/undo", Map.of());

        HttpResponse<String> rejected = post("/income/proposals/" + id + "/reject", Map.of("from", "todo"));

        assertThat(location(rejected)).endsWith("/review/income");
        assertThat(get("/review/income").body()).contains("No possible income source waits for you.").doesNotContain("decision-card");
    }

    @Test
    void theFormOpenedFromTheToDoTabKeepsFromThroughARefusalAndSavingGoesBackToTheTab() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        String form = get("/income/new?proposal=" + id + "&from=todo").body();
        assertThat(form).contains("name=\"from\" value=\"todo\"").contains("href=\"/review/income\"").containsPattern("name=\"name\"[^>]*value=\"Example Client BV\"");
        assertThat(get("/income/new?proposal=" + id).body()).doesNotContain("name=\"from\"").doesNotContain("href=\"/review/income\"");

        Map<String, String> refused = source("", "repeating", "1000.00", "monthly", today().toString());
        refused.put("from", "todo");
        HttpResponse<String> bad = post("/income", refused);
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(bad.body()).contains("name=\"from\" value=\"todo\"").contains("href=\"/review/income\"");
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isZero();

        Map<String, String> create = source("Example Client BV", "repeating", "1000.00", "monthly", today().toString());
        create.put("payer", "Example Client BV");
        create.put("iban", CLIENT_IBAN);
        create.put("from", "todo");
        HttpResponse<String> saved = post("/income", create);

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(location(saved)).endsWith("/review/income");
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(1);
        assertThat(get("/review/income").body()).contains("No possible income source waits for you.");
    }

    @Test
    void theFormOpenedFromTheProposalsPageGoesBackToThatPageOnCancelAndSave() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        assertThat(get("/income/proposals").body()).contains("href=\"/income/new?proposal=" + id + "&amp;from=proposals\"");

        String form = get("/income/new?proposal=" + id + "&from=proposals").body();
        assertThat(form).contains("name=\"from\" value=\"proposals\"").containsPattern("name=\"name\"[^>]*value=\"Example Client BV\"")
                .contains("href=\"/income/proposals\"").doesNotContain("href=\"/review/income\"");
        assertThat(get("/income/new?proposal=" + id).body()).doesNotContain("name=\"from\"").doesNotContain("href=\"/income/proposals\"")
                .doesNotContain("href=\"/review/income\"");

        Map<String, String> refused = source("", "repeating", "1000.00", "monthly", today().toString());
        refused.put("from", "proposals");
        HttpResponse<String> bad = post("/income", refused);
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(bad.body()).contains("name=\"from\" value=\"proposals\"").contains("href=\"/income/proposals\"");
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isZero();

        Map<String, String> create = source("Example Client BV", "repeating", "1000.00", "monthly", today().toString());
        create.put("payer", "Example Client BV");
        create.put("iban", CLIENT_IBAN);
        create.put("from", "proposals");
        HttpResponse<String> saved = post("/income", create);

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(location(saved)).endsWith("/income/proposals");
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(1);
        assertThat(get("/income/proposals").body()).doesNotContain("from=proposals");
    }

    @Test
    void anUnknownFromIsIgnoredAndTheEditFormNeverUsesIt() throws Exception {
        clientPayments(account());
        proposals.detect();
        long id = proposalId();

        assertThat(get("/income/new?proposal=" + id + "&from=elsewhere").body()).doesNotContain("name=\"from\"").doesNotContain("href=\"/income/proposals\"");
        Map<String, String> create = source("Example Client BV", "repeating", "1000.00", "monthly", today().toString());
        create.put("from", "elsewhere");
        HttpResponse<String> saved = post("/income", create);
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(location(saved)).endsWith("/income").doesNotEndWith("/proposals");

        long sourceId = jdbc.sql("select id from income_source").query(Long.class).single();
        String edit = get("/income/" + sourceId + "/edit?from=proposals").body();
        assertThat(edit).doesNotContain("name=\"from\"").doesNotContain("href=\"/income/proposals\"");
    }

    @Test
    void aProposalThatIsNoLongerOpenKeepsCancelOnTheProposalsPage() throws Exception {
        HttpResponse<String> gone = get("/income/new?proposal=999&from=proposals");
        assertThat(gone.statusCode()).isEqualTo(400);
        assertThat(gone.body()).contains("This proposal is no longer open").contains("href=\"/income/proposals\"");
    }
}
