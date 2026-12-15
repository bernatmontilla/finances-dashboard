package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.AccountService;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryService;
import finances.categories.SplitParts;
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
import java.util.Comparator;
import java.util.List;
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
 * The Advances page and the form that links the money that came back, through the real application on a temporary data folder (issue #156): the
 * list with its total and age, a partly repaid advance, the repaid ones folded away, linking and unlinking, and what each refusal says. Fictional
 * data only; dates are built from today, so the test holds on any day.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdvancesPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-advances");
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
    CategoryService categories;

    @Autowired
    IncomeService incomeService;

    private long account;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed booking dates (issue #309)
        for (String table : new String[] {"advance_writeoff", "advance_settlement", "split_advance", "income_choice", "income_expected", "income_source", "budget",
                "transaction_split_part", "transaction_split", "transaction_category", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        // A fresh balance, so the account is not stale unless a test says so.
        accounts.addBalance(account, Money.eur(100000), LocalDate.now(clock));
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String... pairs) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            body.append(body.isEmpty() ? "" : "&").append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private long book(long inAccount, LocalDate day, long cents, String counterparty, String iban) {
        String reference = "ADV-" + (++references);
        transactions.deliver(inAccount, Source.CSV, List.of(new DeliveredTransaction(day, null, cents, "EUR", counterparty, iban, "Fictional payment",
                TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    /** The -90.00 dinner of two days ago: Eating out 30.00, Robin Example 30.00 ("cake") and Alex Sample 30.00. Returns the dinner's id. */
    private long dinner() {
        long id = book(account, today().minusDays(2), -9000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(category("Eating out")), "", "30.00", ""),
                new SplitParts.Row("", "Robin Example", "30.00", "the cake"), new SplitParts.Row("", "Alex Sample", "", "")));
        return id;
    }

    private long advanceOf(long dinner, int position) {
        return categories.split(dinner).orElseThrow().advances().get(position - 1).id();
    }

    private long paidBack(long cents) {
        return book(account, today(), cents, "Robin Example", "NL80SHOP0000000102");
    }

    private HttpResponse<String> link(long back, long advance, String amount) throws Exception {
        return post("/transactions/" + back + "/payback", "advance", String.valueOf(advance), "amount", amount);
    }

    // ----- the page

    @Test
    void withNoAdvancesThePageSaysSoAndShowsZeroOwedWithItsAge() throws Exception {
        HttpResponse<String> response = get("/advances");
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("<h1>Advances</h1>").contains("Owed to you").contains("€0.00").contains("Nobody owes you anything")
                .doesNotContain("advances-table").doesNotContain("id=\"repaid\"");
        assertThat(page).contains("href=\"/advances\" aria-current=\"page\"").containsPattern("aria-current=\"true\">Plan</a>");
    }

    @Test
    void theOpenAdvancesAreListedWithWhoWhatForSinceAndTheRestAndTheTotalLeadsWithItsAge() throws Exception {
        long dinner = dinner();

        String page = get("/advances").body();

        assertThat(page).contains("Owed to you").contains(">€60.00<").contains("class=\"advances-table\"")
                .contains("Robin Example").contains("Alex Sample").contains(DateText.longDate(today().minusDays(2)));
        assertThat(page).as("what for is the part's note, else the counterparty, and links to the transaction")
                .contains(">the cake</a>").contains(">Corner Grocery</a>").contains("href=\"/transactions/" + dinner + "\"");
        assertThat(page).as("the age of what it rests on").contains("Read from transactions").contains("only as current as the latest delivery");
        assertThat(page).as("the total is the summary card").contains("id=\"owed\"").contains("summary-number").doesNotContain("headline-amount");
        assertThat(page.indexOf("Owed to you")).as("the total comes first").isLessThan(page.indexOf("advances-table"));
        assertThat(page).doesNotContain(" of €30.00").doesNotContain("id=\"repaid\"").doesNotContain("Nobody owes you anything");
        String table = page.substring(page.indexOf("class=\"advances-table\""));
        assertThat(table.indexOf("Robin Example")).as("oldest first, in the order of the split").isLessThan(table.indexOf("Alex Sample"));
        assertThat(page).as("the intro is behind Details").contains("<details class=\"details advances-help\">").contains("This pays back an advance");
    }

    @Test
    void aPartlyRepaidAdvanceStaysWithTheRestAndOfTheWholeAndAFullyRepaidOneMovesToTheFoldedList() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);

        assertThat(link(paidBack(2000), robin, "20.00").statusCode()).isEqualTo(302);
        String partly = get("/advances").body();

        assertThat(partly).contains(">€40.00<").contains("of €30.00").contains(">€10.00<").contains("Robin Example").doesNotContain("id=\"repaid\"");

        assertThat(link(paidBack(1000), robin, "10.00").statusCode()).isEqualTo(302);
        String repaid = get("/advances").body();

        assertThat(repaid).contains(">€30.00<").contains("<details id=\"repaid\"").contains("Paid back in full (1)");
        String open = repaid.substring(repaid.indexOf("id=\"open\""), repaid.indexOf("<details id=\"repaid\""));
        assertThat(open).contains("Alex Sample").doesNotContain("Robin Example");
        assertThat(repaid.substring(repaid.indexOf("<details id=\"repaid\""))).contains("Robin Example");
    }

    @Test
    void theTotalIsAlsoShownPerPersonWithTheirOpenRestAndNobodyWithNothingOpen() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long second = book(account, today().minusDays(1), -2000, "Example Gym", "NL53SHOP0000000103");
        categories.setSplit(second, List.of(new SplitParts.Row("", "Robin Example", "5.00", ""), new SplitParts.Row("", "Alex Sample", "15.00", "")));

        String page = get("/advances").body();

        assertThat(page).contains("id=\"owed-people\"").contains("Owed per person");
        String people = page.substring(page.indexOf("id=\"owed-people\""), page.indexOf("</ul>", page.indexOf("id=\"owed-people\"")));
        assertThat(people).contains("Robin Example").contains("2 advances").contains("€35.00").contains("Alex Sample").contains("€45.00");
        assertThat(people.indexOf("Alex Sample")).as("the largest first").isLessThan(people.indexOf("Robin Example"));
        assertThat(page).contains(">€80.00<");

        assertThat(link(paidBack(3000), robin, "30.00").statusCode()).isEqualTo(302);
        String after = get("/advances").body();
        String peopleAfter = after.substring(after.indexOf("id=\"owed-people\""), after.indexOf("</ul>", after.indexOf("id=\"owed-people\"")));
        assertThat(peopleAfter).contains("€5.00").contains("1 advance<").contains("€45.00");
    }

    @Test
    void withNothingOwedThereIsNoPersonList() throws Exception {
        assertThat(get("/advances").body()).doesNotContain("owed-people");
    }

    @Test
    void anAdvanceWhoseTransactionIsATransferIsNotListed() throws Exception {
        long dinner = dinner();
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(dinner).update();

        String page = get("/advances").body();

        assertThat(page).contains("Nobody owes you anything").doesNotContain("Robin Example").contains("€0.00");
    }

    // ----- starting from the advance (issue #519)

    @Test
    void anOpenAdvanceOffersALinkAndThePickerListsTheIncomingRowsThatCouldPayItBackAndThePickFillsInTheAdvance() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long back = paidBack(2000);
        long own = book(account, today(), 5000, "Savings pot", "NL24XMPL0000000002");
        long before = book(account, today().minusDays(10), 4000, "Example Client BV", "NL10SHOP0000000101");
        long linkedElsewhere = paidBack(1000);
        assertThat(link(linkedElsewhere, advanceOf(dinner, 2), "10.00").statusCode()).isEqualTo(302);
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");

        assertThat(get("/advances").body()).contains("href=\"/advances/" + robin + "/payback\"").contains("Link money paid back");

        HttpResponse<String> picker = get("/advances/" + robin + "/payback");
        String page = picker.body();

        assertThat(picker.statusCode()).isEqualTo(200);
        assertThat(page).contains("Which money paid this back?").contains("Robin Example").contains("still owed: €30.00")
                .contains("href=\"/transactions/" + back + "/payback?advance=" + robin + "\"").contains("+ €20.00")
                .contains("<span class=\"amount incoming\">+ €20.00</span>").contains("class=\"row-amount\"")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");
        assertThat(page).as("not before the advance, not from an own account, not already linked")
                .doesNotContain("/transactions/" + before + "/").doesNotContain("/transactions/" + own + "/")
                .doesNotContain("/transactions/" + linkedElsewhere + "/");

        String form = get("/transactions/" + back + "/payback?advance=" + robin).body();
        assertThat(form).as("the advance the owner started from is filled in with what the money can pay").contains("value=\"20.00\"");
        assertThat(get("/transactions/" + back + "/payback").body()).as("without the parameter nothing is filled in").doesNotContain("value=\"20.00\"");
    }

    @Test
    void thePickerOfAnAdvanceThatIsNotOpenIsNotFoundAndWithNothingToPickItSaysSo() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);

        assertThat(get("/advances/" + robin + "/payback").body()).contains("There is no incoming money since this advance");
        assertThat(get("/advances/999999/payback").statusCode()).isEqualTo(404);

        assertThat(link(paidBack(3000), robin, "30.00").statusCode()).isEqualTo(302);
        assertThat(get("/advances/" + robin + "/payback").statusCode()).as("paid back in full: nothing left to link").isEqualTo(404);
    }

    // ----- writing off (issue #517)

    @Test
    void anAdvanceIsWrittenOffFromItsFormCountsAsSpendingLeavesTheOwedListAndCanBeUndone() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long gifts = categories.add("Gifts", Scope.PRIVATE).id();
        assertThat(get("/advances").body()).contains("href=\"/advances/" + robin + "/write-off\"").contains(">Write off<");

        String form = get("/advances/" + robin + "/write-off").body();
        assertThat(form).contains("Write off an advance").contains("action=\"/advances/" + robin + "/write-off\"").contains("Robin Example")
                .contains("<option value=\"" + gifts + "\">Gifts</option>").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");

        HttpResponse<String> saved = post("/advances/" + robin + "/write-off", "category", String.valueOf(gifts));

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/advances#written-off");
        String page = get("/advances").body();
        assertThat(page).contains(">€30.00<").doesNotContain(">€60.00<").contains("<details id=\"written-off\"").contains("Written off (1)")
                .contains("in Gifts").contains("action=\"/advances/" + robin + "/write-off/undo\"");
        String open = page.substring(page.indexOf("id=\"open\""), page.indexOf("<details id=\"written-off\""));
        assertThat(open).contains("Alex Sample").doesNotContain("Robin Example");
        assertThat(get("/transactions/" + dinner).body()).contains("Written off: €30.00 counts as your spending");
        assertThat(get("/transactions/" + dinner + "/split").statusCode()).isEqualTo(200);
        assertThat(post("/transactions/" + dinner + "/split/remove").statusCode()).as("the split is locked").isEqualTo(200);
        assertThat(get("/advances/" + robin + "/write-off").statusCode()).as("not open any more").isEqualTo(404);
        assertThat(post("/advances/" + robin + "/write-off", "category", String.valueOf(gifts)).headers().firstValue("Location").orElse(""))
                .as("writing off twice just shows the list").endsWith("/advances#written-off");

        HttpResponse<String> undone = post("/advances/" + robin + "/write-off/undo");

        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(get("/advances").body()).contains(">€60.00<").doesNotContain("id=\"written-off\"");
        assertThat(post("/advances/" + robin + "/write-off/undo").statusCode()).as("nothing to undo").isEqualTo(404);
    }

    @Test
    void aWriteOffWithoutAUsableCategoryShowsTheFormAgainAndStoresNothingAndALinkToAWrittenOffAdvanceIsRefused() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long business = categories.add("Business only", Scope.BUSINESS).id();

        HttpResponse<String> refused = post("/advances/" + robin + "/write-off", "category", String.valueOf(business));
        HttpResponse<String> empty = post("/advances/" + robin + "/write-off", "category", "x");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("That category cannot be used").contains("Write off an advance");
        assertThat(empty.body()).contains("That category cannot be used");
        FieldErrorsPagesTest.assertNamesField(refused, "writeoff-category");
        FieldErrorsPagesTest.assertNamesField(empty, "writeoff-category");
        assertThat(get("/advances/" + robin + "/write-off").body()).doesNotContain("aria-invalid").doesNotContain("field-error");
        assertThat(post("/advances/999999/write-off", "category", "1").statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from advance_writeoff").query(Long.class).single()).isZero();

        jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (?, ?, '2026-11-25T10:00:00Z')")
                .params(robin, category("Eating out")).update();
        HttpResponse<String> linked = link(paidBack(3000), robin, "30.00");
        assertThat(linked.statusCode()).isEqualTo(200);
        assertThat(linked.body()).contains("An advance was written off");
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();
    }

    // ----- linking

    @Test
    void theRepaymentFormListsTheOpenAdvancesAndSavingLinksUnlinkingRestoresAndTheRowIsNoIncome() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long back = paidBack(3000);
        assertThat(get("/income").body()).as("an unlinked payment is other income").contains("Robin Example");

        String form = get("/transactions/" + back + "/payback").body();
        assertThat(form).contains("This pays back an advance").contains("action=\"/transactions/" + back + "/payback\"")
                .contains("name=\"advance\" value=\"" + robin + "\"").contains("name=\"advance\" value=\"" + advanceOf(dinner, 2) + "\"")
                .contains("Paid back for Robin Example").contains("still owed €30.00").contains("can be at most €30.00")
                .contains("<span class=\"amount incoming\">+ €30.00</span>")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");
        assertThat(get("/transactions/" + back).body()).contains("This pays back an advance").contains("/transactions/" + back + "/payback");

        HttpResponse<String> saved = link(back, robin, "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + back + "#payback");
        String row = get("/transactions/" + back).body();
        assertThat(row).contains("Pays back").contains("Robin Example").contains("€30.00").contains("Edit").contains("Unlink")
                .contains("action=\"/transactions/" + back + "/payback/remove\"").contains("not income and not a refund");
        assertThat(row).as("a repayment cannot be split").doesNotContain("Split this transaction");
        String afterLink = get("/advances").body();
        assertThat(afterLink).contains(">€30.00<").contains("Paid back in full (1)");
        assertThat(afterLink.substring(afterLink.indexOf("id=\"open\""), afterLink.indexOf("<details id=\"repaid\""))).doesNotContain("Robin Example");
        assertThat(get("/income").body()).as("no income, not even other income").doesNotContain("Robin Example");
        assertThat(get("/transactions/" + dinner).body()).contains("Paid back").contains("Advanced for Alex Sample");

        HttpResponse<String> edit = get("/transactions/" + back + "/payback");
        assertThat(edit.body()).contains("value=\"30.00\"");

        HttpResponse<String> unlinked = post("/transactions/" + back + "/payback/remove");

        assertThat(unlinked.statusCode()).isEqualTo(302);
        assertThat(get("/advances").body()).contains(">€60.00<").contains("Robin Example");
        assertThat(get("/income").body()).contains("Robin Example");
        assertThat(get("/transactions/" + back).body()).doesNotContain("Unlink").contains("This pays back an advance");
        assertThat(post("/transactions/999999/payback/remove").statusCode()).isEqualTo(404);
    }

    @Test
    void oneRepaymentCanBeSharedOverSeveralAdvances() throws Exception {
        long dinner = dinner();
        long back = paidBack(6000);

        HttpResponse<String> saved = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "30.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        String page = get("/advances").body();
        assertThat(page).contains("Nobody owes you anything").contains("Paid back in full (2)");
    }

    @Test
    void moreThanTheMoneyShowsTheDifferenceKeepsWhatWasTypedAndStoresNothingAndLessIsSavedWithTheRestCountingAsIncome() throws Exception {
        long dinner = dinner();
        long back = paidBack(5000);

        HttpResponse<String> over = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "30.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "30.00");

        assertThat(over.statusCode()).isEqualTo(200);
        assertThat(over.body()).contains("role=\"alert\"").contains("€10.00 more than this money").contains("value=\"30.00\"").contains("Nothing was saved");
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();

        HttpResponse<String> less = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "25.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "20.00");

        assertThat(less.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isEqualTo(2);
        assertThat(get("/transactions/" + back).body()).contains("id=\"payback-rest\"").contains("€5.00 of this money is not linked to an advance");
        String income = get("/income").body();
        assertThat(income).as("the rest is other income").contains("Robin Example").contains("€5.00");
        assertThat(get("/advances").body()).contains(">€15.00<");
    }

    @Test
    void aWhollyLinkedRepaymentShowsNoRestAndNoIncome() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);
        assertThat(link(back, advanceOf(dinner, 1), "30.00").statusCode()).isEqualTo(302);

        assertThat(get("/transactions/" + back).body()).doesNotContain("payback-rest").contains("is not income and not a refund");
        assertThat(get("/income").body()).doesNotContain("Robin Example");
    }

    @Test
    void theErrorsOfALinkAreShownAndNothingIsStored() throws Exception {
        long dinner = dinner();
        long back = paidBack(5000);
        assertThat(link(paidBack(3100), advanceOf(dinner, 1), "31.00").body()).contains("more than what is still owed");
        assertThat(link(back, advanceOf(dinner, 1), "").body()).contains("Fill in an amount");
        assertThat(link(back, advanceOf(dinner, 1), "-5.00").body()).contains("no minus sign");
        assertThat(link(back, 987654, "50.00").body()).contains("not open any more");
    }

    // ----- field errors next to the field of the split and payback forms (issue #708)

    @Test
    void aSplitRefusalThatIsAboutOneRowMarksThatRowAsNumberedOnThePageNotAmongTheUsedOnes() throws Exception {
        long id = book(account, today().minusDays(1), -123456, "Corner Grocery", "NL10SHOP0000000101");
        String eating = String.valueOf(category("Eating out"));

        HttpResponse<String> refused = post("/transactions/" + id + "/split", "category", eating, "person", "", "amount", "10.00", "note", "",
                "category", "", "person", "", "amount", "", "note", "", "category", eating, "person", "", "amount", "abc", "note", "");

        assertThat(refused.statusCode()).isEqualTo(200);
        String body = refused.body();
        assertThat(body).contains("<a class=\"error-link\" href=\"#amount-3\">Go to the field</a>").contains("<p id=\"amount-3-error\" class=\"field-error\">");
        assertThat(body).containsPattern("<input\\b[^>]*\\bid=\"amount-3\"[^>]*aria-invalid=\"true\"[^>]*aria-describedby=\"amount-3-error\"");
        assertThat(body).as("only the row with the mistake is marked").containsOnlyOnce("aria-invalid=\"true\"").doesNotContain("amount-2-error");
        assertThat(jdbc.sql("select count(*) from transaction_split").query(Long.class).single()).isZero();
    }

    @Test
    void aSplitThatDoesNotAddUpIsARefusalOfTheWholeFormWithNoFieldMarked() throws Exception {
        long id = book(account, today().minusDays(1), -123456, "Corner Grocery", "NL10SHOP0000000101");
        String eating = String.valueOf(category("Eating out"));

        HttpResponse<String> refused = post("/transactions/" + id + "/split", "category", eating, "person", "", "amount", "100.00", "note", "",
                "category", eating, "person", "", "amount", "12.34", "note", "");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("class=\"error\" role=\"alert\"").contains("€1,122.22").doesNotContain("class=\"error-link\"")
                .doesNotContain("aria-invalid=\"true\"").doesNotContain("class=\"field-error\"");
    }

    @Test
    void aPaybackAmountThatIsRefusedMarksTheRowOfThatAdvanceAndASumOfAllMarksNothing() throws Exception {
        long dinner = dinner();
        long back = paidBack(5000);

        HttpResponse<String> refused = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "10.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "99.00");

        assertThat(refused.statusCode()).isEqualTo(200);
        String body = refused.body();
        assertThat(body).contains("<a class=\"error-link\" href=\"#amount-2\">Go to the field</a>").contains("<p id=\"amount-2-error\" class=\"field-error\">");
        assertThat(body).containsPattern("<input\\b[^>]*\\bid=\"amount-2\"[^>]*aria-invalid=\"true\"[^>]*aria-describedby=\"amount-2-error\"");
        assertThat(body).containsOnlyOnce("aria-invalid=\"true\"");

        HttpResponse<String> over = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "30.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "30.00");

        assertThat(over.statusCode()).isEqualTo(200);
        assertThat(over.body()).contains("class=\"error\" role=\"alert\"").doesNotContain("class=\"error-link\"").doesNotContain("aria-invalid=\"true\"")
                .doesNotContain("class=\"field-error\"");
    }

    @Test
    void anOutgoingRowIsShownWithItsMinusAndNotAsIncomeAndAGetOfARefusedRowIsANoticeNotAnError() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long outgoing = book(account, today(), -3000, "Corner Grocery", "NL10SHOP0000000101");
        long ownAccount = book(account, today(), 3000, "Sam Voorbeeld", "NL24XMPL0000000002");
        long split = paidBack(3000);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(category("Eating out")), "", "20.00", ""),
                new SplitParts.Row(String.valueOf(category("Eating out")), "", "10.00", "")));
        long incomeLinked = paidBack(4000);
        incomeService.link(incomeLinked, incomeService.create("Example Client BV", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", null).id(),
                java.time.YearMonth.from(today()));

        String page = get("/transactions/" + outgoing + "/payback").body();
        assertThat(page).contains("<span class=\"amount\">− €30.00</span>").doesNotContain("-€30.00")
                .doesNotContain("amount incoming").contains("id=\"refused\" class=\"notice\"")
                .contains("Only booked incoming money of a private account can pay back an advance.").doesNotContain("Nothing was saved")
                .doesNotContain("role=\"alert\"").doesNotContain("There are no open advances");
        assertThat(get("/transactions/" + ownAccount + "/payback").body()).contains("id=\"refused\"").contains("came from one of your own accounts")
                .doesNotContain("Nothing was saved").doesNotContain("role=\"alert\"");
        assertThat(get("/transactions/" + split + "/payback").body()).contains("id=\"refused\"").contains("This transaction is split")
                .doesNotContain("Nothing was saved").doesNotContain("role=\"alert\"");
        assertThat(get("/transactions/" + incomeLinked + "/payback").body()).contains("id=\"refused\"").contains("linked on the Income page")
                .doesNotContain("Nothing was saved").doesNotContain("role=\"alert\"");

        String refusedSave = link(outgoing, robin, "30.00").body();
        assertThat(refusedSave).contains("Only booked incoming money of a private account can pay back an advance. Nothing was saved.")
                .contains("role=\"alert\"").doesNotContain("id=\"refused\"");
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();
    }

    @Test
    void aRowThatCannotBeARepaymentShowsWhyAndNoFormAndSavingIsRefused() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long ownAccount = book(account, today(), 3000, "Sam Voorbeeld", "NL24XMPL0000000002");
        long outgoing = book(account, today(), -3000, "Corner Grocery", "NL10SHOP0000000101");

        String own = get("/transactions/" + ownAccount + "/payback").body();
        assertThat(own).contains("came from one of your own accounts").doesNotContain("name=\"amount\"");
        assertThat(link(ownAccount, robin, "30.00").body()).contains("came from one of your own accounts");
        assertThat(get("/transactions/" + outgoing + "/payback").body()).contains("Only booked incoming money");
        assertThat(link(outgoing, robin, "30.00").body()).contains("Only booked incoming money");
        assertThat(get("/transactions/" + ownAccount).body()).as("no offer to link a transfer-like row").doesNotContain("This pays back an advance");
        assertThat(get("/transactions/" + outgoing).body()).doesNotContain("This pays back an advance");
        assertThat(get("/transactions/999999/payback").statusCode()).isEqualTo(404);
        assertThat(post("/transactions/999999/payback", "advance", "1", "amount", "1.00").statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();
    }

    @Test
    void aRowWithAnIncomeLinkOrASplitIsRefusedAndTheOfferIsNotShown() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long linkedIncome = paidBack(3000);
        jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) values (?, null, null, '2026-11-01T10:00:00Z')")
                .param(linkedIncome).update();
        long split = paidBack(3000);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(category("Eating out")), "10.00", ""),
                new SplitParts.Row(String.valueOf(category("Shopping")), "", "")));

        assertThat(link(linkedIncome, robin, "30.00").body()).contains("linked on the Income page");
        assertThat(link(split, robin, "30.00").body()).contains("This transaction is split");
        assertThat(get("/transactions/" + linkedIncome).body()).doesNotContain("This pays back an advance");
        assertThat(get("/transactions/" + split).body()).doesNotContain("This pays back an advance");
    }

    // ----- layout and log

    @Test
    void theAdvancePagesAreForAPhoneWithNoStyleAttributeAndOnlyTheLocalScript() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);
        link(back, advanceOf(dinner, 1), "10.00");
        link(paidBack(2000), advanceOf(dinner, 1), "20.00");

        for (String path : new String[] {"/advances", "/transactions/" + back + "/payback", "/transactions/" + back, "/transactions/" + dinner + "/split"}) {
            String page = get(path).body();
            assertThat(page).as(path).contains("name=\"viewport\"").doesNotContain("style=\"").doesNotContain("http://").doesNotContain("https://")
                    .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        }
        String css = Files.readString(Path.of("src/main/resources/static/app.css"));
        assertThat(css).contains(".advances-table { display: block; width: 100%;").contains("@media (min-width: 64rem)")
                .contains(".advances-table td a { display: inline-flex; align-items: center; min-height: var(--tap); }");
    }

    @Test
    void nothingTheseCallsLogHoldsANameAnAmountOrAnIban() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);
        LogCapture log = LogCapture.open();
        try (log) {
            get("/advances");
            link(back, advanceOf(dinner, 1), "30.00");
            link(back, advanceOf(dinner, 1), "31.00");
            get("/transactions/" + back);
            post("/transactions/" + back + "/payback/remove");
            get("/advances");
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).contains("Linked money paid back to 1 advances").contains("Unlinked money paid back")
                .doesNotContain("Robin Example", "Alex Sample", "the cake", "Corner Grocery", "30.00", "3000", "9000", "NL80SHOP0000000102", "NL10SHOP0000000101");
    }
}
