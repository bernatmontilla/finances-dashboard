package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DebtKind;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostService;
import finances.accounts.Removal;
import finances.accounts.ReservationService;
import finances.money.Money;
import finances.money.Rhythm;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.Assignment;
import finances.categories.CategoryService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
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

/** The transactions pages through the real application on a temporary data folder. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransactionsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-transactions");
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
    finances.accounts.DebtService debts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ReservationService reservations;

    @Autowired
    FixedCostService fixedCosts;

    @Autowired
    CategoryService categories;

    @Autowired
    finances.accounts.IncomeService income;

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private long idOf(long account, String reference) {
        return jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(account, reference).query(Long.class).single();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static DeliveredTransaction booked(LocalDate date, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, "NL10SHOP0000000101", description,
                TransactionStatus.BOOKED, reference, "raw");
    }

    @BeforeEach
    void inboxStartsEarly() {
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
    }

    @Test
    void aRowKeepsItsAccountInTheTextOfThePhoneLineAndItsDescriptionInTheTitle() throws Exception {
        long id = accounts.addManual("Phone Line Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 11, 5), -1234, "Phone Shop", "A rather long description of the purchase", "PHONE-1")));

        String page = get("/transactions").body();

        String row = page.substring(page.indexOf("Phone Shop"), page.indexOf("</td>", page.indexOf("Phone Shop")));
        assertThat(row).contains("class=\"sub-text\" title=\"A rather long description of the purchase\"");
        String phone = row.substring(row.indexOf("class=\"only-phone\""));
        assertThat(phone).contains("Phone Line Account");
    }

    /** Issue #373: the filter applies on change through the local script; the form itself still has its buttons and sends with GET without it. */
    @Test
    void theFilterFormKeepsItsButtonsAndTheScriptSubmitsItOnChange() throws Exception {
        String page = get("/transactions").body();
        String form = page.substring(page.indexOf("<form method=\"get\""), page.indexOf("</form>", page.indexOf("<form method=\"get\"")));
        assertThat(form).contains("class=\"filter-form card\"").contains("action=\"/transactions\"");
        assertThat(form.split("type=\"submit\"", -1).length - 1).as("submit buttons the form has without the script").isEqualTo(1);
        assertThat(page).as("no inline script, no handler: the one tag").doesNotContain(" onchange=").contains("<script src=\"/app.js\" defer></script>");

        String script = get("/app.js").body();
        assertThat(script).contains("form.filter-form").contains("addEventListener(\"change\"").contains("requestSubmit")
                .contains("button[type=submit]").contains("button.hidden = true");
        assertThat(page).as("said before the first control, and only where it is true: hidden until the script runs")
                .containsPattern("(?s)<p class=\"muted filter-live\" hidden(=\"hidden\")?>The list updates when you change a filter\\.</p>\\s*<form method=\"get\"");
        assertThat(script).contains("filter-live");
        assertThat(script).as("a reload, not a request of its own").doesNotContain("fetch(");
    }

    // ----- the filter card (issue #726)

    private static String filtersTag(String page) {
        int start = page.indexOf("<details class=\"filters\"");
        return page.substring(start, page.indexOf('>', start) + 1);
    }

    private static String cardOf(String page) {
        int start = page.indexOf("<form method=\"get\"");
        return page.substring(start, page.indexOf("<details class=\"filters\"", start));
    }

    @Test
    void theCardShowsSearchMonthAndAccountAndFoldsTheRestBehindMoreFilters() throws Exception {
        String page = get("/transactions").body();

        String card = cardOf(page);
        assertThat(card).contains("id=\"q\" name=\"q\"").contains("id=\"month\" name=\"month\"").contains("id=\"account\" name=\"account\"")
                .contains("Any time").contains("All accounts");
        for (String folded : List.of("scope", "from", "to", "direction", "category", "min", "max")) {
            assertThat(card).as(folded).doesNotContain("id=\"" + folded + "\" name=\"" + folded + "\"");
            assertThat(page.substring(page.indexOf("<details class=\"filters\""))).as(folded).contains("id=\"" + folded + "\" name=\"" + folded + "\"");
        }
        assertThat(filtersTag(page)).as("closed without a filter").doesNotContain("open");
        assertThat(filtersTag(get("/transactions?q=corner").body())).as("closed for the search phrase").doesNotContain("open");
        assertThat(filtersTag(get("/transactions?direction=out").body())).as("a filter in use is a pill, the fold stays closed").doesNotContain("open");
        assertThat(filtersTag(get("/transactions?min=5").body())).as("a filter in use is a pill, the fold stays closed").doesNotContain("open");
        assertThat(filtersTag(get("/transactions?scope=private").body())).as("a filter in use is a pill, the fold stays closed").doesNotContain("open");
    }

    @Test
    void theMonthSelectListsTwentyFourMonthsAndSelectsTheMonthOfTheDates() throws Exception {
        java.time.YearMonth current = java.time.YearMonth.from(accounts.today());
        java.time.YearMonth chosen = current.minusMonths(2);

        String none = cardOf(get("/transactions").body());
        assertThat(none).contains("value=\"" + current + "\"").contains("value=\"" + current.minusMonths(23) + "\"")
                .doesNotContain("value=\"" + current.minusMonths(24) + "\"").contains(DateText.monthAndYear(current));
        assertThat(none).contains("<option value=\"\" selected=\"selected\">Any time</option>");

        String whole = get("/transactions?from=" + chosen.atDay(1) + "&to=" + chosen.atEndOfMonth()).body();
        // The option the filter already has posts an empty month, so a date typed next to it is never overridden; the others post their month.
        assertThat(cardOf(whole)).contains("<option value=\"\" selected=\"selected\">" + DateText.monthAndYear(chosen) + "</option>")
                .contains("<option value=\"any\">Any time</option>").contains("<option value=\"" + current + "\">" + DateText.monthAndYear(current) + "</option>")
                .doesNotContain("Dates under More filters");
        assertThat(filtersTag(whole)).doesNotContain("open");

        String part = get("/transactions?from=" + chosen.atDay(3) + "&to=" + chosen.atDay(20)).body();
        assertThat(cardOf(part)).contains("<option value=\"\" selected=\"selected\">Dates under More filters</option>")
                .contains("<option value=\"" + chosen + "\">" + DateText.monthAndYear(chosen) + "</option>");
        assertThat(filtersTag(part)).as("a filter in use is a pill, the fold stays closed").doesNotContain("open");
    }

    @Test
    void aChosenMonthGoesBackToTheSameListWithItsFirstAndLastDayAndKeepsTheOtherFilters() throws Exception {
        HttpResponse<String> month = get("/transactions?month=2026-11&q=Corner&sort=amount&order=asc&page=3&from=2020-01-01");

        assertThat(month.statusCode()).isEqualTo(302);
        assertThat(month.headers().firstValue("Location").orElse("")).endsWith("/transactions?q=Corner&from=2026-11-01&to=2026-11-30&sort=amount&order=asc");
        HttpResponse<String> leap = get("/transactions?month=2028-02");
        assertThat(leap.headers().firstValue("Location").orElse("")).endsWith("/transactions?from=2028-02-01&to=2028-02-29");
        HttpResponse<String> any = get("/transactions?month=any&from=2026-11-01&to=2026-11-30&q=Corner&select=1");
        assertThat(any.statusCode()).isEqualTo(302);
        assertThat(any.headers().firstValue("Location").orElse("")).endsWith("/transactions?q=Corner&select=1");
        HttpResponse<String> left = get("/transactions?month=&from=2026-11-03&to=2026-11-20");
        assertThat(left.statusCode()).as("an empty month leaves the dates as they are").isEqualTo(200);
        assertThat(left.body()).contains("value=\"2026-11-03\"").contains("value=\"2026-11-20\"");
    }

    @Test
    void aMonthThatIsNotAMonthShowsItsErrorAndNoListAndNoTotals() throws Exception {
        long id = accounts.addManual("Month Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 11, 5), -1234, "Month Shop", "Month row", "MONTH-1")));

        for (String bad : List.of("2026-13", "november", "2026-1")) {
            HttpResponse<String> page = get("/transactions?month=" + bad);
            assertThat(page.statusCode()).as(bad).isEqualTo(200);
            assertThat(page.body()).as(bad).contains("Month: choose a month from the list.").doesNotContain("Month row").doesNotContain("transactions</strong>")
                    .doesNotContain("class=\"totals\"");
        }
    }

    @Test
    void theAccountSelectShowsOneAccountAndSeveralAreTickedUnderMoreFiltersAndFilterAsAUnion() throws Exception {
        long one = accounts.addManual("Union Account Alpha", Scope.PRIVATE, Kind.CURRENT, "").id();
        long two = accounts.addManual("Union Account Beta", Scope.PRIVATE, Kind.CURRENT, "").id();
        long three = accounts.addManual("Union Account Gamma", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(one, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 5), -100, "Union Shop", "Union alpha row", "UN-1")));
        transactions.deliver(two, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 6), -200, "Union Shop", "Union beta row", "UN-2")));
        transactions.deliver(three, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 7), -300, "Union Shop", "Union gamma row", "UN-3")));

        String single = get("/transactions?account=" + one).body();
        assertThat(cardOf(single)).contains("<option value=\"" + one + "\" selected=\"selected\">Union Account Alpha</option>").doesNotContain("Several accounts");
        assertThat(single.substring(single.indexOf("<details class=\"filters\""))).doesNotContain("checked=\"checked\"");
        assertThat(filtersTag(single)).doesNotContain("open");
        assertThat(single).contains("Union alpha row").doesNotContain("Union beta row");

        String several = get("/transactions?account=" + one + "," + two).body();
        assertThat(cardOf(several)).contains("<option value=\"\" selected=\"selected\">Several accounts</option>");
        assertThat(filtersTag(several)).as("a filter in use is a pill, the fold stays closed").doesNotContain("open");
        assertThat(several.split("checked=\"checked\"", -1).length - 1).isEqualTo(2);
        assertThat(several).contains("Union alpha row").contains("Union beta row").doesNotContain("Union gamma row");

        // The select (empty: all accounts) posts next to the ticked boxes: still the union of the boxes, and the address stays clean.
        HttpResponse<String> posted = get("/transactions?q=&month=&account=&account=" + one + "&account=" + two + "&scope=&from=&to=");
        assertThat(posted.statusCode()).isEqualTo(200);
        assertThat(posted.body()).contains("Union alpha row").contains("Union beta row").doesNotContain("Union gamma row");
        HttpResponse<String> monthAndAccounts = get("/transactions?month=2026-10&account=&account=" + one + "&account=" + two);
        assertThat(monthAndAccounts.headers().firstValue("Location").orElse("")).endsWith("/transactions?account=" + one + "," + two + "&from=2026-10-01&to=2026-10-31");
    }

    @Test
    void theLineUnderTheCardHasTheCountAndTheAgeOfTheOldestDeliveryOfTheAccountsTheListCovers() throws Exception {
        long fresh = accounts.addManual("Age Account Fresh", Scope.PRIVATE, Kind.CURRENT, "").id();
        long old = accounts.addManual("Age Account Old", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(fresh, Source.CSV, List.of(booked(LocalDate.now().minusDays(1), -100, "Age Shop", "Age fresh row", "AG-1")));
        transactions.deliver(old, Source.CSV, List.of(booked(LocalDate.now().minusDays(9), -200, "Age Shop", "Age old row", "AG-2")));
        jdbc.sql("update account set transactions_delivered_at = ? where id = ?")
                .params(java.time.Instant.now().minus(java.time.Duration.ofDays(8)).toString(), old).update();

        String one = get("/transactions?account=" + fresh).body();
        assertThat(one).contains("1 transaction").containsPattern("Transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>");
        String both = get("/transactions?q=age").body();
        assertThat(both).contains("2 transactions").containsPattern("Transactions</span>\\s*<details[^>]*>\\s*<summary>8 days ago</summary>");
        assertThat(both.indexOf("2 transactions")).as("the count line comes before the table").isLessThan(both.indexOf("<table"));
    }

    @Test
    void theTableHasNoFoldInARowAndTheTitlesCarryTheWholeText() throws Exception {
        long id = accounts.addManual("Table Fold Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        String longName = "Example Insurance " + "Very Long Counterparty Name ".repeat(6).strip();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.now(), -4321, longName, words(120), "TF-1")));
        transactions.setNote(idOf(id, "TF-1"), "Remember this");

        for (String path : List.of("/transactions?account=" + id, "/accounts/" + id)) {
            String page = get(path).body();
            String body = page.substring(page.indexOf("<tbody"), page.indexOf("</tbody>"));
            assertThat(body).as(path).doesNotContain("<details").doesNotContain("<summary");
            assertThat(body).as(path).contains("title=\"" + longName + "\"").contains("title=\"" + words(120) + " \u00b7 Remember this\"");
            assertThat(body).as(path).contains("<time datetime=\"" + LocalDate.now() + "\"").contains(">\u2212 \u20ac43.21<");
        }
    }

    @Test
    void aDateOfAnEarlierYearShowsItsYearAndOneOfThisYearDoesNot() throws Exception {
        long id = accounts.addManual("Year Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate thisYear = LocalDate.of(accounts.today().getYear(), 1, 12);
        LocalDate earlier = LocalDate.of(accounts.today().getYear() - 1, 12, 12);
        transactions.deliver(id, Source.CSV, List.of(booked(thisYear, 1250, "Year Client", "Year one", "YR-1"), booked(earlier, -4321, "Year Shop", "Year two", "YR-2")));

        String page = get("/transactions?account=" + id).body();
        assertThat(page).contains(">12 Jan<").contains(">12 Dec " + earlier.getYear() + "<").contains("datetime=\"" + thisYear + "\"")
                .contains("title=\"12 January " + thisYear.getYear() + "\"").contains(">+ \u20ac12.50<");
    }

    @Test
    void aRowWithoutACategoryShowsAWarningTagAndACategorisedOneShowsItsNameAsATag() throws Exception {
        long id = accounts.addManual("Tag Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.now(), -500, "Tag Shop", "tag one", "TG-1"), booked(LocalDate.now(), -600, "Tag Gym", "tag two", "TG-2")));
        long groceries = categoryByName("Groceries");
        categories.setHand(idOf(id, "TG-1"), groceries);

        String body = get("/transactions?account=" + id).body();
        // The category of a row leads to where it is changed (one tap), no longer to the list of that category; that list is a link in the dialog.
        String back = java.util.regex.Pattern.quote("?back=account%3D" + id + "#category\"");
        assertThat(body).containsPattern("<a class=\"tag warn\" href=\"/transactions/" + idOf(id, "TG-2") + back + "[^>]*data-category=\"\"[^>]*>\u26a0 no category</a>")
                .containsPattern("<a class=\"tag cat-name\" href=\"/transactions/" + idOf(id, "TG-1") + back + "[^>]*data-category=\"" + groceries + "\"[^>]*data-scope=\"private\"");
    }

    // ----- the category changed from the list itself (docs/decisions/payments-list-one-tap.md)

    private static String dialogOf(String page) {
        return page.substring(page.indexOf("<dialog"), page.indexOf("</dialog>"));
    }

    @Test
    void theListHasOneDialogWithEveryActiveCategoryAndTheScopeEachFits() throws Exception {
        long id = accounts.addManual("Dialog Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.now(), -500, "Dialog Shop", "one", "DG-1"), booked(LocalDate.now(), -600, "Dialog Shop", "two", "DG-2")));
        long business = categories.add("Dialog business only", Scope.BUSINESS).id();
        long archived = categories.add("Dialog archived", null).id();
        categories.archive(archived);

        String page = get("/transactions?account=" + id).body();
        assertThat(page).containsOnlyOnce("<dialog");
        String dialog = dialogOf(page);
        assertThat(dialog).contains("name=\"category\" value=\"" + categoryByName("Groceries") + "\"").contains("value=\"none\"")
                .containsPattern("value=\"" + business + "\" class=\"pill\" data-scope=\"business\"").doesNotContain("value=\"" + archived + "\"")
                .contains("name=\"return\" value=\"list\"").contains("name=\"back\" value=\"account=" + id + "\"");
        assertThat(get("/transactions?select=1&account=" + id).body()).as("choosing several rows has its own way to set a category").doesNotContain("<dialog");
        assertThat(get("/transactions?q=nothing-like-this").body()).as("no row, no dialog").doesNotContain("<dialog");
        categories.archive(business);
    }

    @Test
    void aCategoryChangedFromTheListComesBackToTheSameListAtTheRowAndSaysWhatChanged() throws Exception {
        long id = accounts.addManual("Tap Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(bookedWithout(null, -500, "Tap Shop", "one", "TP-1")));
        long row = idOf(id, "TP-1");
        long groceries = categoryByName("Groceries");

        HttpResponse<String> saved = post("/transactions/" + row + "/category", Map.of("category", String.valueOf(groceries), "return", "list", "back", "account=" + id + "&evil=//example.com"));

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/transactions?account=" + id + "&changed=" + row + "#row-" + row).doesNotContain("evil");
        assertThat(categories.assignment(row).how()).isEqualTo(Assignment.How.HAND);
        String page = get("/transactions?account=" + id + "&changed=" + row).body();
        assertThat(page).contains("class=\"who-link\" id=\"row-" + row + "\"").contains("Tap Shop: Groceries")
                .contains("href=\"/transactions/" + row + "?offer=1&amp;back=account%3D" + id + "#category\"").contains("Make it a rule");

        HttpResponse<String> none = post("/transactions/" + row + "/category", Map.of("category", "none", "return", "list", "back", ""));
        assertThat(none.headers().firstValue("Location").orElse("")).endsWith("/transactions?changed=" + row + "#row-" + row);
        assertThat(get("/transactions?changed=" + row).body()).contains("Tap Shop: no category").doesNotContain("Make it a rule");
        assertThat(get("/transactions?changed=999999999").body()).doesNotContain("id=\"changed\"");
        assertThat(get("/transactions?changed=abc").body()).doesNotContain("id=\"changed\"");
    }

    @Test
    void aRowThatLeavesTheListWithItsNewCategoryBringsThePageBackToTheRowBesideIt() throws Exception {
        long id = accounts.addManual("Beside Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(bookedWithout(null, -500, "Beside Shop", "one", "BS-1"), bookedWithout(null, -600, "Beside Gym", "two", "BS-2")));
        long row = idOf(id, "BS-1");
        long beside = idOf(id, "BS-2");
        String list = "category=none&account=" + id;

        HttpResponse<String> saved = post("/transactions/" + row + "/category",
                Map.of("category", String.valueOf(categoryByName("Groceries")), "return", "list", "back", list, "near", String.valueOf(beside)));

        String location = saved.headers().firstValue("Location").orElse("");
        assertThat(location).contains("&changed=" + row + "&near=" + beside).endsWith("#row-" + row);
        String page = get(location.substring(location.indexOf("/transactions"), location.indexOf('#'))).body();
        assertThat(page).contains("Beside Shop: Groceries").contains("<span class=\"gone\" id=\"row-" + row + "\"></span>").contains("id=\"row-" + beside + "\"");
        assertThat(get("/transactions?account=" + id + "&changed=" + row + "&near=" + beside).body()).as("the row itself is there").doesNotContain("class=\"gone\"");
        assertThat(get("/transactions?" + list + "&changed=" + row + "&near=x").body()).doesNotContain("class=\"gone\"");
    }

    @Test
    void aRowWithoutACounterpartyOffersNoRuleAndWhileChoosingRowsACategoryLeadsNowhere() throws Exception {
        long id = accounts.addManual("Nameless Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of( // long ago, so it is not on the first page the other tests read
                new DeliveredTransaction(LocalDate.of(2020, 1, 5), null, -500, "EUR", null, null, "one", TransactionStatus.BOOKED, "NL-1", "raw")));
        long row = idOf(id, "NL-1");
        categories.setHand(row, categoryByName("Groceries"));

        assertThat(get("/transactions?changed=" + row).body()).contains("(no counterparty): Groceries").doesNotContain("Make it a rule");
        assertThat(get("/transactions?account=" + id).body()).contains("/transactions/" + row + "?back=account%3D" + id + "#category");
        assertThat(get("/transactions?select=1&account=" + id).body()).as("a tap would lose the ticks").contains("class=\"tag cat-name\"").doesNotContain("#category");
    }

    @Test
    void aCategoryThatDoesNotFitIsRefusedFromTheListWithItsReasonAndNothingChanges() throws Exception {
        long id = accounts.addManual("Refuse Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(bookedWithout(null, -500, "Refuse Shop", "one", "RF-1")));
        long row = idOf(id, "RF-1");
        long business = categories.add("Refuse business only", Scope.BUSINESS).id();

        HttpResponse<String> refused = post("/transactions/" + row + "/category", Map.of("category", String.valueOf(business), "return", "list", "back", ""));

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("class=\"error\" role=\"alert\"");
        assertThat(categories.assignment(row).how()).isEqualTo(Assignment.How.NONE);
        categories.archive(business);
    }

    @Test
    void theTransactionPageOffersTheMostUsedCategoriesAsButtonsAndFoldsTheWholeList() throws Exception {
        long id = accounts.addManual("Quick Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(bookedWithout(null, -500, "Quick Shop", "one", "QK-1")));
        long row = idOf(id, "QK-1");

        String page = get("/transactions/" + row).body();
        assertThat(page).contains("One tap files it under").containsPattern("name=\"category\" value=\"[0-9]+\" class=\"pill\"")
                .containsPattern("(?s)<details class=\"one-all\">\\s*<summary>All categories\u2026</summary>.*id=\"categoryChoice\"");
        assertThat(post("/transactions/" + row + "/category", Map.of("category", "abc")).body()).as("a refusal opens the list it is about")
                .contains("<details class=\"one-all\" open=\"open\">");
    }

    @Test
    void aNewAccountShowsThatNothingWasDeliveredAndHasNoTransactions() throws Exception {
        long id = accounts.addManual("Quiet Account", Scope.PRIVATE, Kind.CURRENT, "").id();

        String page = get("/accounts/" + id).body();
        assertThat(page).contains("No transactions yet.").contains("No transactions delivered yet").doesNotContain("<summary>Transactions (");
        assertThat(get("/accounts").body()).contains("No transactions delivered yet");
        assertThat(get("/transactions").statusCode()).isEqualTo(200);
    }

    /** A fictional description of exactly this many characters, no spaces at the ends. */
    private static String words(int length) {
        return ("Insurance premium for the whole year " + "x".repeat(length)).substring(0, length);
    }

    @Test
    void aLongDescriptionIsCutToOneLineWithTheWholeTextInItsTitleOnBothPagesAndTheTransactionPageHasItAll() throws Exception {
        long id = accounts.addManual("Clip Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        String longText = words(71);
        String exactly = words(70);
        assertThat(longText).hasSize(71);
        assertThat(exactly).hasSize(70);
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.now().minusDays(2), -1000, "Example Insurance", longText, "CLIP-LONG"),
                booked(LocalDate.now().minusDays(3), -1000, "Example Gym", exactly, "CLIP-EXACT"),
                booked(LocalDate.now().minusDays(4), -1000, "Example Energy", "", "CLIP-EMPTY")));

        for (String path : List.of("/transactions", "/accounts/" + id)) {
            String page = get(path).body();
            // Issue #726: a row holds no fold; the text is cut to one line by the stylesheet and the whole of it is in the title.
            assertThat(page).as(path).contains("<span class=\"sub-text\" title=\"" + longText + "\">" + longText + "</span>");
            assertThat(page).as(path).contains("<span class=\"sub-text\" title=\"" + exactly + "\">" + exactly + "</span>");
            assertThat(page).as(path).doesNotContain("<details class=\"clip");
        }
        assertThat(get("/transactions/" + idOf(id, "CLIP-LONG")).body()).contains(longText);
    }

    @Test
    void aNoteSitsAfterTheDescriptionOnTheSameLineWithTheWholeTextInItsTitleAndTheTransactionPageHasIt() throws Exception {
        long id = accounts.addManual("Clip Note Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        String longNote = "Remember to ask about the invoice " + "n".repeat(60);
        String shortNote = "Remember the invoice";
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.now().minusDays(2), -1000, "Clipnote Insurance", "Policy one", "CN-LONG"),
                booked(LocalDate.now().minusDays(3), -1000, "Clipnote Gym", "Policy two", "CN-SHORT")));
        transactions.setNote(idOf(id, "CN-LONG"), longNote);
        transactions.setNote(idOf(id, "CN-SHORT"), shortNote);

        for (String path : List.of("/transactions?q=clipnote", "/accounts/" + id)) {
            String page = get(path).body();
            String whole = "Policy one \u00b7 " + longNote;
            assertThat(page).as(path).contains("<span class=\"sub-text\" title=\"" + whole + "\">" + whole + "</span>");
            assertThat(page).as(path).contains(">Policy two \u00b7 " + shortNote + "</span>");
            assertThat(page).as(path).doesNotContain("<details class=\"clip");
        }
        assertThat(get("/transactions/" + idOf(id, "CN-LONG")).body()).contains(longNote);
    }

    @Test
    void aLongDescriptionInTheHeaderOfTheSplitPageIsCutOffAndOpensToTheWholeText() throws Exception {
        long id = accounts.addManual("Clip Split Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        String longText = "Annual premium of the car policy " + "y".repeat(100);
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.now().minusDays(2), -1000, "Clipsplit Insurance", longText, "CS-LONG"),
                booked(LocalDate.now().minusDays(3), -1000, "Clipsplit Gym", "Short description", "CS-SHORT")));

        String page = get("/transactions/" + idOf(id, "CS-LONG") + "/split").body();
        assertThat(page).contains("<details class=\"clip muted\"><summary><span class=\"clip-text\">" + longText + "</span></summary></details>");
        assertThat(page.split(longText, -1).length - 1).isEqualTo(1);
        String shortPage = get("/transactions/" + idOf(id, "CS-SHORT") + "/split").body();
        assertThat(shortPage).contains("<span class=\"muted\">Short description</span>").doesNotContain("class=\"clip");
    }

    @Test
    void anAccountPageListsItsTransactionsNewestFirstWithPendingMarkAndDeliveryDate() throws Exception {
        long id = accounts.addManual("Everyday Spending", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                booked(today.minusDays(5), -1234, "Corner Grocery", "Weekly groceries", "R1"),
                booked(today.minusDays(1), 123456, "Example Client BV", "Invoice 7", "R2"),
                new DeliveredTransaction(today, null, -4500, "EUR", "Example Insurance", null, "Premium",
                        TransactionStatus.PENDING, null, "raw")));
        long first = transactions.forAccount(id, 0).items().getFirst().id();
        transactions.setNote(first, "Check this one");

        String page = get("/accounts/" + id).body();

        assertThat(page).contains("Corner Grocery").contains("Weekly groceries").contains("\u2212 \u20ac12.34")
                .contains("+ \u20ac1,234.56").contains("\u2212 \u20ac45.00").contains("Check this one");
        assertThat(page.indexOf("Example Insurance")).isLessThan(page.indexOf("Example Client BV"));
        assertThat(page.indexOf("Example Client BV")).isLessThan(page.indexOf("Corner Grocery"));
        assertThat(page).containsOnlyOnce(">pending<");
        assertThat(page).contains("Transactions delivered " + DateText.longDate(today)).containsPattern("\\(today \\d\\d:\\d\\d\\)");
        assertThat(get("/accounts").body()).contains("Transactions delivered " + DateText.longDate(today));
        // A label that names what is dated, then the age as a badge; the date opens on tap or hover (issues #110, #304).
        assertThat(page).containsPattern("Transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>")
                .contains("title=\"Transactions delivered " + DateText.longDate(today) + "\"");
        assertThat(get("/accounts").body()).containsPattern("Transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>");
    }

    @Test
    void anIncomingRowIsMarkedAndKeepsItsFigureAndAnOutgoingOneKeepsItsMinus() throws Exception {
        long id = accounts.addManual("Marked Account", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002").id();
        LocalDate today = LocalDate.now();
        transactions.deliver(id, Source.CSV, List.of(
                booked(today.minusDays(2), -1234, "Corner Grocery", "Weekly groceries", "M1"),
                booked(today.minusDays(1), 123456, "Example Client BV", "Invoice 8", "M2")));

        String page = get("/accounts/" + id).body();

        assertThat(page).containsOnlyOnce("<tr role=\"row\" class=\"incoming\">").containsOnlyOnce("class=\"amount incoming\"");
        assertThat(page).contains(">+ \u20ac1,234.56<").contains(">\u2212 \u20ac12.34<");
        String incoming = page.substring(page.indexOf("<tr role=\"row\" class=\"incoming\">"));
        assertThat(incoming.substring(0, incoming.indexOf("</tr>"))).contains("Example Client BV").doesNotContain("Corner Grocery");
    }

    @Test
    void aCardPaymentShowsItsMerchantInTheListsAndTheTransactionPageHoldsWhatTheBankDelivered() throws Exception {
        long id = accounts.addManual("Card Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        String card = "BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234";
        transactions.deliver(id, Source.CSV, List.of(
                new DeliveredTransaction(LocalDate.of(2027, 5, 5), null, -1234, "EUR", null, null, card, TransactionStatus.BOOKED, "CARD-1", "raw"),
                new DeliveredTransaction(LocalDate.of(2027, 5, 4), null, -2000, "EUR", "Example Energy", null, "Advance May", TransactionStatus.BOOKED,
                        "PLAIN-1", "raw")));

        for (String path : List.of("/transactions", "/accounts/" + id)) {
            String page = get(path).body();
            assertThat(page.indexOf("Corner Grocery")).as(path).isPositive();
            assertThat(page).doesNotContain("(no counterparty)");
            // Issue #726: no fold in a row, so the list has no "As delivered"; the transaction page shows the delivered text in full.
            assertThat(page).as(path).doesNotContain("As delivered").doesNotContain("<details class=\"as-delivered\"");
        }
        assertThat(get("/transactions/" + idOf(id, "CARD-1")).body()).contains("BEA, Example Pay*Corner Grocery NR:XX123456");
    }

    @Test
    void textThatDiffersOnlyInSpacesHasNoAsDeliveredSection() throws Exception {
        long id = accounts.addManual("Spaces Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2027, 7, 7), -500, "Example  Gym", "Day   pass", "SPACES-1")));

        assertThat(get("/accounts/" + id).body()).contains("Day pass").doesNotContain("As delivered");
    }

    @Test
    void aRestoredOlderBackupShowsTheDeliveredTextUntilTheCleanFieldsAreDerived() throws Exception {
        long id = accounts.addManual("Restored Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2027, 6, 6), -500, "Example Gym via Example Pay", "Membership Restored", "RESTORED-1")));
        jdbc.sql("update transactions set clean_counterparty = null, clean_counterparty_iban = null, clean_description = null, "
                + "clean_pattern = null, clean_version = null where account_id = ?").param(id).update();

        String page = get("/accounts/" + id).body();

        assertThat(page).contains("Example Gym via Example Pay").contains("Membership Restored").doesNotContain("As delivered");
    }

    @Test
    void theTransactionsOfAnAccountArePagedAndTheLinksWork() throws Exception {
        long id = accounts.addManual("Busy Account", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003").id();
        List<DeliveredTransaction> many = new ArrayList<>();
        int total = TransactionService.PAGE_SIZE + 3;
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < total; i++) {
            many.add(booked(start.plusDays(i), -(i + 1), "Corner Grocery", "Item number " + i, "BUSY-" + i));
        }
        transactions.deliver(id, Source.CSV, many);

        // The full table is the Transactions tab of the account (issue #755); the overview holds the newest ten rows and no pager.
        String first = get("/accounts/" + id + "/transactions").body();
        assertThat(first).contains("Item number " + (total - 1)).doesNotContain("Item number 0<").contains("Older transactions");
        assertThat(first).doesNotContain("Newer transactions");
        assertThat(first).contains("/accounts/" + id + "/transactions?page=1");

        String second = get("/accounts/" + id + "/transactions?page=1").body();
        assertThat(second).contains("Item number 0<").contains("Item number 2<").doesNotContain("Item number " + (total - 1) + "<");
        assertThat(second).contains("Newer transactions").doesNotContain("Older transactions");

        assertThat(get("/accounts/" + id + "/transactions?page=abc").body()).contains("Item number " + (total - 1));
        assertThat(get("/accounts/" + id + "/transactions?page=-4").statusCode()).isEqualTo(200);
        assertThat(get("/accounts/" + id + "/transactions?page=99").body()).contains("No transactions on this page.");
        assertThat(get("/accounts/" + id).body()).doesNotContain("Older transactions").doesNotContain("Item number 12<");
    }

    @Test
    void theTransactionsPageShowsEveryAccountsTransactionsWithTheAccountName() throws Exception {
        long one = accounts.addManual("Account One Alpha", Scope.PRIVATE, Kind.CURRENT, "").id();
        long two = accounts.addManual("Account Two Beta", Scope.BUSINESS, Kind.CURRENT, "").id();
        LocalDate day = LocalDate.of(2027, 3, 3);
        transactions.deliver(one, Source.CSV, List.of(booked(day, -100, "Example Telecom", "Phone Alpha", "A1")));
        transactions.deliver(two, Source.BANK, List.of(booked(day.plusDays(1), -200, "Example Gym", "Gym Beta", "B1")));

        String page = get("/transactions").body();

        assertThat(page).contains("All transactions").contains("Phone Alpha").contains("Gym Beta");
        assertThat(page).contains("Account One Alpha").contains("Account Two Beta");
        assertThat(page.indexOf("Gym Beta")).isLessThan(page.indexOf("Phone Alpha"));
        assertThat(page).contains("Last delivery per account");
    }

    @Test
    void anArchivedAccountKeepsItsTransactionsVisible() throws Exception {
        long id = accounts.addManual("Old Account Gamma", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2027, 5, 5), -100, "Example Landlord", "Rent Gamma", "G1")));
        accounts.archive(id);

        assertThat(get("/transactions").body()).contains("Rent Gamma");
        assertThat(get("/accounts/" + id).body()).contains("Rent Gamma");
    }

    @Test
    void theTransactionsPagesFitAPhoneAndSupportDarkMode() throws Exception {
        long id = accounts.addManual("Phone Account Delta", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 5), -1234, "Example Gym Phone", "Pass", "PHONE-1")));
        long one = idOf(id, "PHONE-1");
        for (String path : new String[] {"/transactions", "/accounts/" + id, "/transactions?account=" + id + "&from=2026-10-01", "/transactions/" + one}) {
            assertThat(get(path).body()).as(path).contains("name=\"viewport\"").contains("name=\"color-scheme\"");
        }
        String css = get("/app.css").body();
        assertThat(css).contains("prefers-color-scheme: dark").contains(".transactions").contains("details.filters").contains("dl.fields")
                .contains("@media (max-width: 30rem)").contains("overflow-wrap");
    }

    // ----- search, filters, totals (issue #84)

    @Test
    void searchingNarrowsTheListShowsTheTotalsAndSaysWhichFiltersTheyCover() throws Exception {
        long one = accounts.addManual("Search Account Alpha", Scope.PRIVATE, Kind.CURRENT, "").id();
        long two = accounts.addManual("Search Account Beta", Scope.BUSINESS, Kind.CURRENT, "").id();
        transactions.deliver(one, Source.CSV, List.of(
                booked(LocalDate.of(2026, 10, 5), -1234, "Quokka Grocery", "Weekly Quokka shop", "SQ1"),
                booked(LocalDate.of(2026, 10, 6), 10000, "Quokka Client BV", "Quokka invoice", "SQ2"),
                booked(LocalDate.of(2026, 11, 6), -500, "Quokka Grocery", "Quokka in November", "SQ3"),
                booked(LocalDate.of(2026, 10, 7), -999, "Example Telecom", "Phone line", "SQ4")));
        transactions.deliver(two, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 8), -2000, "Quokka Supplies", "Quokka business", "SQ5")));

        String page = get("/transactions?q=QUOKKA&account=" + one + "&from=2026-10-01&to=2026-10-31").body();

        assertThat(page).contains("Weekly Quokka shop").contains("Quokka invoice")
                .doesNotContain("Quokka in November").doesNotContain("Phone line").doesNotContain("Quokka business");
        assertThat(page).contains("2 transactions").contains("In: €100.00").contains("Out: -€12.34");
        assertThat(page).contains("search &quot;QUOKKA&quot;").contains("account Search Account Alpha").contains("<span>October 2026</span>");
        assertThat(page).contains("Clear filters").contains("href=\"/transactions\"");
        assertThat(page).contains("value=\"QUOKKA\"").contains("value=\"2026-10-01\"").contains("<details class=\"filters\"");
        assertThat(page).contains("This month").contains("Last month").contains("This year").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void severalAccountsAreTickedInTheFormListedTogetherAndKeptInTheLinks() throws Exception {
        long one = accounts.addManual("Several Account Alpha", Scope.PRIVATE, Kind.CURRENT, "").id();
        long two = accounts.addManual("Several Account Beta", Scope.PRIVATE, Kind.CURRENT, "").id();
        long three = accounts.addManual("Several Account Gamma", Scope.BUSINESS, Kind.CURRENT, "").id();
        transactions.deliver(one, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 5), -100, "Okapi Shop", "Okapi in alpha", "SV1")));
        transactions.deliver(two, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 6), -200, "Okapi Shop", "Okapi in beta", "SV2")));
        transactions.deliver(three, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 7), -400, "Okapi Shop", "Okapi in gamma", "SV3")));

        String page = get("/transactions?q=okapi&account=" + one + "&account=" + three).body();

        assertThat(page).contains("Okapi in alpha").contains("Okapi in gamma").doesNotContain("Okapi in beta");
        assertThat(page).contains("account Several Account Alpha, Several Account Gamma").contains("2 transactions").contains("Out: -€5.00");
        assertThat(page).containsPattern("name=\"account\" value=\"" + one + "\" checked")
                .doesNotContainPattern("name=\"account\" value=\"" + two + "\" checked")
                .containsPattern("name=\"account\" value=\"" + three + "\" checked");
        assertThat(page).contains("<details class=\"filters\">");
        assertThat(get("/transactions?account=" + one + "&account=x").body()).contains("Account: this is not an account.");
    }

    @Test
    void theSearchFindsACounterpartyByItsIban() throws Exception {
        long id = accounts.addManual("Iban Search Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(
                bookedWithout("NL80SHOP0000000102", -100, "Ibantest Shop", "Ibantest second", "IB1"),
                bookedWithout("NL53SHOP0000000103", -200, "Ibantest Shop", "Ibantest third", "IB2")));

        String page = get("/transactions?q=NL80+SHOP0000000102").body();

        assertThat(page).contains("Ibantest second").doesNotContain("Ibantest third");
        assertThat(get("/transactions").body()).contains("Search counterparty, description or IBAN");
    }

    @Test
    void anIncomeSourceFilterListsTheRowsTheIncomePageCountsForItAndKeepsItInTheLinksAndTheExport() throws Exception {
        long id = accounts.addManual("Income Filter Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        finances.accounts.IncomeSource source = income.create("Wombat Grant", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null,
                "Wombat Foundation", "NL90XMPL0000000777");
        transactions.deliver(id, Source.CSV, List.of(
                bookedWithout("NL90XMPL0000000777", 12500, "Wombat Foundation", "Wombat grant October", "IF1"),
                bookedWithout("NL90XMPL0000000777", 2500, "Wombat Foundation", "Wombat grant November", "IF2"),
                bookedWithout("NL10SHOP0000000101", 700, "Corner Wombat Shop", "Wombat refund", "IF3")));

        String page = get("/transactions?income=" + source.id()).body();

        assertThat(page).contains("Wombat grant October").contains("Wombat grant November").doesNotContain("Wombat refund");
        assertThat(page).contains("2 transactions").contains("In: €150.00").contains("income source Wombat Grant");
        assertThat(page).contains("<option value=\"" + source.id() + "\" selected=\"selected\">Wombat Grant</option>")
                .contains("<details class=\"filters\">");
        assertThat(page).contains("name=\"income\" value=\"" + source.id() + "\"");
        assertThat(get("/transactions?income=" + source.id() + "&q=november").body()).contains("1 transaction").contains("Wombat grant November")
                .doesNotContain("Wombat grant October");
        assertThat(get("/transactions?income=abc").body()).contains("Income source: this is not an income source.");
        assertThat(get("/transactions?income=999999").body()).contains("Income source: this is not an income source.").doesNotContain("Wombat grant");
        HttpResponse<String> csv = post("/transactions/export", Map.of("income", String.valueOf(source.id())));
        assertThat(csv.body()).contains("Wombat grant October").contains("Wombat grant November").doesNotContain("Wombat refund");
    }

    @Test
    void otherIncomeIsAChoiceOfTheIncomeFilterListingTheRowsOfNoSourceWithoutACategoryAndKeepsItInTheLinksAndTheExport() throws Exception {
        long id = accounts.addManual("Other Income Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        income.create("Quokka Grant", finances.accounts.IncomeKind.IRREGULAR, null, null, null, null, "Quokka Foundation", "NL90XMPL0000000778");
        long groceries = categories.categories().stream().filter(c -> c.name().equals("Groceries")).findFirst().orElseThrow().id();
        transactions.deliver(id, Source.CSV, List.of(
                bookedWithout("NL90XMPL0000000778", 12500, "Quokka Foundation", "Quokka grant October", "OI1"),
                bookedWithout("NL10SHOP0000000101", 700, "Corner Quokka Shop", "Quokka gift", "OI2"),
                bookedWithout("NL80SHOP0000000102", 900, "Quokka Landlord", "Quokka refund", "OI3")));
        categories.setHand(idOf(id, "OI3"), groceries);

        String page = get("/transactions?income=other&q=quokka").body();

        assertThat(page).contains("Quokka gift").doesNotContain("Quokka grant October").doesNotContain("Quokka refund");
        assertThat(page).contains("1 transaction").contains("In: €7.00").contains("other income");
        assertThat(get("/transactions?income=other").body()).as("without the search the rows of other tests may be in it").contains("Quokka gift");
        assertThat(page).contains("<option value=\"other\" selected=\"selected\">Other income</option>")
                .contains("<details class=\"filters\">").contains("name=\"income\" value=\"other\"");
        assertThat(get("/transactions?income=other&q=gift").body()).contains("1 transaction").contains("Quokka gift");
        assertThat(get("/transactions?income=other&q=october").body()).doesNotContain("Quokka grant October").contains("0 transactions");
        assertThat(get("/transactions?income=0").body()).contains("Income source: this is not an income source.");
        assertThat(get("/transactions?income=others").body()).contains("Income source: this is not an income source.");
        assertThat(get("/transactions").body()).contains("<option value=\"other\">Other income</option>");
        HttpResponse<String> csv = post("/transactions/export", Map.of("income", "other", "q", "quokka"));
        assertThat(csv.body()).contains("Quokka gift").doesNotContain("Quokka grant October").doesNotContain("Quokka refund");
    }

    @Test
    void chosenRowsGetOneCategoryFromThePageAndARefusalStoresNothingAndKeepsTheTicks() throws Exception {
        long id = accounts.addManual("Choose Rows Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.of(2026, 10, 5), -100, "Axolotl Shop", "Axolotl one", "CR1"),
                booked(LocalDate.of(2026, 10, 6), -200, "Axolotl Cafe", "Axolotl two", "CR2"),
                booked(LocalDate.of(2026, 10, 7), -300, "Axolotl Other", "Axolotl three", "CR3")));
        long one = idOf(id, "CR1");
        long two = idOf(id, "CR2");
        long three = idOf(id, "CR3");
        long groceries = categories.categories().stream().filter(c -> c.name().equals("Groceries")).findFirst().orElseThrow().id();

        String plain = get("/transactions?q=axolotl").body();
        assertThat(plain).contains("Choose several rows").doesNotContain("name=\"ids\"").doesNotContain("action=\"/transactions/categorise\"");
        String choosing = get("/transactions?q=axolotl&select=1").body();
        assertThat(choosing).contains("Stop choosing rows").contains("action=\"/transactions/categorise\"").contains("name=\"pick\"")
                .contains("name=\"ids\" value=\"" + one + "\"").contains("name=\"q\" value=\"axolotl\"")
                .contains("aria-label=\"Choose the transaction of 5 October 2026, Axolotl Shop, − €1.00\"");

        HttpResponse<String> done = post("/transactions/categorise", Map.of("q", "axolotl", "ids", one + "," + "x", "pick", String.valueOf(groceries)));
        assertThat(done.statusCode()).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElseThrow()).endsWith("/transactions?q=axolotl&set=1#set");
        String after = get("/transactions?q=axolotl&set=1").body();
        assertThat(after).contains("1 transaction given the chosen category.");
        assertThat(categories.assignment(one).categoryName()).isEqualTo("Groceries");
        assertThat(categories.assignment(two).has()).isFalse();

        HttpResponse<String> nothing = post("/transactions/categorise", Map.of("q", "axolotl", "pick", String.valueOf(groceries)));
        assertThat(nothing.statusCode()).isEqualTo(200);
        assertThat(nothing.body()).contains("No transaction is ticked. Nothing was saved.").contains("name=\"pick\"");
        assertThat(categories.assignment(three).has()).isFalse();
    }

    @Test
    void choosingRowsSurvivesPagingAndSortingAndEveryRowOfThePageCanBeTickedWithoutTheScript() throws Exception {
        long id = accounts.addManual("Choose All Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i < TransactionService.PAGE_SIZE + 3; i++) {
            many.add(booked(LocalDate.of(2026, 3, 1).plusDays(i % 20), -(100 + i), "Okapi Shop", "Okapi item " + i, "OK-" + i));
        }
        transactions.deliver(id, Source.CSV, many);
        String base = "/transactions?q=okapi&account=" + id;

        String plain = get(base).body();
        assertThat(plain).containsOnlyOnce("select=1") // only the link that starts choosing
                .doesNotContain("Choose all rows on this page").doesNotContain("name=\"select\"");

        String choosing = get(base + "&select=1").body();
        assertThat(choosing).contains("Choose all rows on this page").contains("Stop choosing rows")
                .contains("name=\"select\" value=\"1\"") // the filter form keeps the mode
                .contains("href=\"" + (base + "&select=1&page=1").replace("&", "&amp;") + "\"") // the pager
                .contains("href=\"" + (base + "&sort=date&order=asc&select=1").replace("&", "&amp;") + "\"") // a sort header
                .contains("href=\"" + (base + "&select=1&all=1").replace("&", "&amp;") + "\"")
                .doesNotContain("checked=\"checked\" name=\"ids\"").doesNotContain("name=\"ids\" value=\"1\" checked");
        assertThat(ticks(choosing)).isZero();
        assertThat(choosing).contains("href=\"" + base.replace("&", "&amp;") + "\""); // stop choosing leaves the mode

        String all = get(base + "&select=1&all=1").body();
        assertThat(ticks(all)).isEqualTo(TransactionService.PAGE_SIZE);
        assertThat(all).contains("Untick all rows").doesNotContain("Choose all rows on this page")
                .contains("href=\"" + (base + "&select=1&page=1").replace("&", "&amp;") + "\""); // the ticks do not travel with the pager

        String second = get(base + "&select=1&page=1&all=1").body();
        assertThat(ticks(second)).isEqualTo(3);

        // All ticked is not the mode off: without select there is nothing to tick.
        assertThat(ticks(get(base + "&all=1").body())).isZero();
    }

    private static int ticks(String page) {
        int count = 0;
        Matcher matcher = Pattern.compile("<input[^>]*name=\"ids\"[^>]*>").matcher(page);
        while (matcher.find()) {
            if (matcher.group().contains("checked=\"checked\"")) {
                count++;
            }
        }
        return count;
    }

    @Test
    void theHintOfAPrivateExpenseShowsOnItsPageAndFiltersTheListAndTheExport() throws Exception {
        var bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(
                new DeliveredTransaction(LocalDate.of(2026, 10, 2), null, -4000, "EUR", "Tapir Grocery", null, "Tapir with hint", TransactionStatus.BOOKED, "TH-1",
                        "{\"reference\":\"TH-1\",\"category_hint\":\"tapir-food\"}"),
                new DeliveredTransaction(LocalDate.of(2026, 10, 3), null, -5000, "EUR", "Tapir Other", null, "Tapir without hint", TransactionStatus.BOOKED, "TH-2",
                        "{\"reference\":\"TH-2\"}")), LocalDate.of(2026, 10, 1), Removal.GUARDED);
        long with = idOf(bookkeeping.id(), "TH-1");
        long without = idOf(bookkeeping.id(), "TH-2");

        String one = get("/transactions/" + with).body();
        assertThat(one).contains("Category hint (bookkeeping tool)").contains("tapir-food")
                .contains("href=\"/transactions?hint=tapir-food\"").contains("Show the transactions with this hint");
        assertThat(get("/transactions/" + without).body()).doesNotContain("Category hint (bookkeeping tool)");

        String filtered = get("/transactions?q=tapir&hint=TAPIR-food").body();
        assertThat(filtered).contains("Tapir with hint").doesNotContain("Tapir without hint").contains("hint TAPIR-food")
                .contains("name=\"hint\" type=\"text\"").contains("name=\"hint\" value=\"TAPIR-food\"");
        String listed = get("/transactions?q=tapir").body();
        assertThat(listed).contains("Tapir with hint").contains("Tapir without hint");

        HttpResponse<String> csv = post("/transactions/export", Map.of("q", "tapir", "hint", "tapir-food"));
        assertThat(csv.body()).contains("Tapir with hint").doesNotContain("Tapir without hint");
    }

    @Test
    void aTransactionThatIsAConfirmedPaymentOfADebtSaysSoAndLinksToTheDebtAndAnotherOneDoesNot() throws Exception {
        long everyday = accounts.addManual("Debt Link Everyday", Scope.PRIVATE, Kind.CURRENT, "").id();
        var loan = accounts.addManual("Tapir Loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        debts.addTerms(loan.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"));
        accounts.addBalance(loan.id(), Money.parse("5000.00"), LocalDate.of(2026, 2, 1));
        transactions.deliver(everyday, Source.CSV, List.of(
                new DeliveredTransaction(LocalDate.of(2026, 3, 2), null, -20000, "EUR", "Example Bank", "NL67XMPL0000000004", "Tapir loan month", TransactionStatus.BOOKED, "DL-1", "raw"),
                booked(LocalDate.of(2026, 3, 3), -20000, "Example Bank", "Tapir not linked", "DL-2")));
        long linked = idOf(everyday, "DL-1");
        long plain = idOf(everyday, "DL-2");
        debts.link(loan.id(), linked);

        assertThat(get("/transactions/" + linked).body()).contains("Confirmed as a payment on the debt Tapir Loan")
                .contains("href=\"/accounts/" + loan.id() + "\"");
        assertThat(get("/transactions/" + plain).body()).doesNotContain("Confirmed as a payment on the debt");
    }

    @Test
    void aTransactionOpenedFromAFilteredListGoesBackToThatListEvenAfterSavingANote() throws Exception {
        long id = accounts.addManual("Back Link Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 5), -100, "Capybara Shop", "Capybara one", "BL1")));
        long one = idOf(id, "BL1");

        String list = get("/transactions?q=capybara&sort=amount&order=asc").body();
        String href = "/transactions/" + one + "?back=q%3Dcapybara%26sort%3Damount%26order%3Dasc";
        assertThat(list).contains("href=\"" + href + "\"");
        assertThat(get("/transactions").body()).contains("href=\"/transactions/" + one + "\"");

        String detail = get(href).body();
        assertThat(detail).contains("href=\"/transactions?q=capybara&amp;sort=amount&amp;order=asc\"").contains("Back to the list")
                .contains("name=\"back\" value=\"q=capybara&amp;sort=amount&amp;order=asc\"");
        assertThat(get("/transactions/" + one).body()).contains("All transactions").doesNotContain("name=\"back\"");

        HttpResponse<String> saved = post("/transactions/" + one + "/note", Map.of("note", "kept", "back", "q=capybara&sort=amount&order=asc"));
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith(href);
        HttpResponse<String> hostile = post("/transactions/" + one + "/note", Map.of("note", "kept", "back", "next=https://example.com/&q=x"));
        assertThat(hostile.headers().firstValue("Location").orElseThrow()).endsWith("/transactions/" + one + "?back=q%3Dx");
        assertThat(get("/transactions/" + one + "?back=%2F%2Fexample.com").body()).contains("href=\"/transactions\"").doesNotContain("example.com");
    }

    @Test
    void withoutFiltersThePageHasNoChipAndNothingToClearAndTheOtherFiltersAreFolded() throws Exception {
        String page = get("/transactions").body();

        assertThat(page).as("nothing to say when nothing is filtered").doesNotContain("class=\"applied\"").doesNotContain("Clear filters");
        assertThat(page).contains("<details class=\"filters\">").doesNotContain("open=\"open\"");
        assertThat(get("/transactions?q=only+the+search").body()).contains("<details class=\"filters\">").doesNotContain("open=\"open\"");
    }

    @Test
    void pendingTransactionsAreCountedButNotAdded() throws Exception {
        long id = accounts.addManual("Pending Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.of(2026, 9, 1), -2500, "Narwhal Shop", "Narwhal paid", "PN1"),
                new DeliveredTransaction(LocalDate.of(2026, 9, 2), null, -1000, "EUR", "Narwhal Shop", null, "Narwhal waiting",
                        TransactionStatus.PENDING, null, "raw")));

        String page = get("/transactions?q=narwhal").body();

        assertThat(page).contains("2 transactions").contains("1 pending, not in the sums").contains("Out: -€25.00");
    }

    @Test
    void aFilteredPagerKeepsEveryFilterInItsLinks() throws Exception {
        long id = accounts.addManual("Paged Filter Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i <= TransactionService.PAGE_SIZE; i++) {
            many.add(booked(LocalDate.of(2026, 1, 1).plusDays(i), -100, "Platypus Shop", "Platypus item " + i, "PF-" + i));
        }
        transactions.deliver(id, Source.CSV, many);

        String first = get("/transactions?q=platypus&account=" + id).body();
        assertThat(first).contains("51 transactions").contains("Older transactions")
                .contains("href=\"/transactions?q=platypus&amp;account=" + id + "&amp;page=1\"").doesNotContain("Platypus item 0<");

        String second = get("/transactions?q=platypus&account=" + id + "&page=1").body();
        assertThat(second).contains("Platypus item 0<").contains("Newer transactions")
                .contains("href=\"/transactions?q=platypus&amp;account=" + id + "\"");
    }

    @Test
    void theTransactionsTableSortsByAColumnAndTheAddressKeepsTheOrderEverywhere() throws Exception {
        long id = accounts.addManual("Sorted Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        List<DeliveredTransaction> many = new ArrayList<>();
        many.add(booked(LocalDate.of(2026, 2, 1), -1234, "Narwhal Alpha", "Sortable small", "SO-S"));
        many.add(booked(LocalDate.of(2026, 2, 2), -123456, "Narwhal Beta", "Sortable large", "SO-L"));
        for (int i = 0; i < TransactionService.PAGE_SIZE; i++) {
            many.add(booked(LocalDate.of(2026, 3, 1).plusDays(i % 20), -100, "Narwhal Gamma", "Sortable filler " + i, "SO-" + i));
        }
        transactions.deliver(id, Source.CSV, many);
        String base = "/transactions?q=narwhal&account=" + id + "&scope=private";

        String plain = get(base).body();
        assertThat(plain).containsOnlyOnce("aria-sort=\"descending\"").contains("newest first")
                .contains("href=\"" + base.replace("&", "&amp;") + "&amp;sort=date&amp;order=asc\"")
                .doesNotContain("name=\"sort\"");

        String byAmount = get(base + "&sort=amount&order=desc").body();
        assertThat(byAmount).contains("largest first").containsOnlyOnce("aria-sort=\"descending\"").contains("aria-sort=\"none\"")
                .contains("href=\"" + base.replace("&", "&amp;") + "&amp;sort=amount&amp;order=asc\"")
                .contains("name=\"sort\" value=\"amount\"").contains("name=\"order\" value=\"desc\"")
                .contains("sort=amount&amp;order=desc&amp;page=1");
        assertThat(byAmount.indexOf("Sortable large")).isPositive().isLessThan(byAmount.indexOf("Sortable small"));
        assertThat(byAmount.indexOf("Sortable small")).isLessThan(byAmount.indexOf("Sortable filler"));
        // The quick choices keep the order; the export form never has it.
        assertThat(byAmount).containsPattern("href=\"[^\"]*from=[^\"]*sort=amount&amp;order=desc\"");
        String exportForm = byAmount.substring(byAmount.indexOf("class=\"export-form\""), byAmount.indexOf("</form>", byAmount.indexOf("class=\"export-form\"")));
        assertThat(exportForm).doesNotContain("name=\"sort\"").doesNotContain("name=\"order\"");

        String second = get(base + "&sort=amount&order=desc&page=1").body();
        assertThat(second).contains("sort=amount&amp;order=desc").contains("Newer transactions");

        String bogus = get(base + "&sort=bogus&order=x").body();
        assertThat(bogus).contains("newest first").doesNotContain("name=\"sort\"");
        assertThat(get(base + "&sort=counterparty&order=asc").body()).contains("A to Z");
    }

    @Test
    void theTableOfAnAccountPageSortsByAColumnAndKeepsTheOrderInItsLinks() throws Exception {
        long id = accounts.addManual("Account Sorted", Scope.PRIVATE, Kind.CURRENT, "").id();
        List<DeliveredTransaction> many = new ArrayList<>();
        many.add(booked(LocalDate.of(2026, 2, 1), -1234, "Quokka Alpha", "Accsort small", "AS-S"));
        many.add(booked(LocalDate.of(2026, 2, 2), -123456, "Quokka Beta", "Accsort large", "AS-L"));
        for (int i = 0; i < TransactionService.PAGE_SIZE; i++) {
            many.add(booked(LocalDate.of(2026, 3, 1).plusDays(i % 20), -100, "Quokka Gamma", "Accsort filler " + i, "AS-" + i));
        }
        transactions.deliver(id, Source.CSV, many);
        String base = "/accounts/" + id + "/transactions";

        String plain = get(base).body();
        assertThat(plain).containsOnlyOnce("aria-sort=\"descending\"").contains("newest first")
                .contains("href=\"" + base + "?sort=date&amp;order=asc\"")
                .contains("href=\"" + base + "?sort=category&amp;order=asc\"")
                .doesNotContain("sort=account")
                .doesNotContain("?back=");

        String byAmount = get(base + "?sort=amount&order=desc").body();
        assertThat(byAmount).contains("largest first").containsOnlyOnce("aria-sort=\"descending\"")
                .contains("href=\"" + base + "?sort=amount&amp;order=asc\"")
                .contains("href=\"" + base + "?sort=amount&amp;order=desc&amp;page=1\"")
                .doesNotContain("?back=");
        assertThat(byAmount.indexOf("Accsort large")).isPositive().isLessThan(byAmount.indexOf("Accsort small"));
        assertThat(byAmount.indexOf("Accsort small")).isLessThan(byAmount.indexOf("Accsort filler"));

        assertThat(get(base + "?sort=bogus&order=x").body()).contains("newest first").doesNotContain("sort=bogus");
    }

    @Test
    void aFilterThatCannotBeReadShowsItsErrorAndNeitherListNorTotals() throws Exception {
        for (String query : List.of("from=2026-13-01", "min=abc", "from=2026-10-31&to=2026-10-01", "min=50&max=10", "scope=other",
                "direction=sideways", "account=abc", "max=-3")) {
            HttpResponse<String> response = get("/transactions?" + query);
            String page = response.body();
            assertThat(response.statusCode()).as(query).isEqualTo(200);
            assertThat(page).as(query).contains("role=\"alert\"").doesNotContain("In: ").doesNotContain("transactions-table");
        }
        assertThat(get("/transactions?from=2026-13-01").body()).contains("From: this is not a date.");
        assertThat(get("/transactions?min=abc").body()).contains("Smallest amount: this is not an amount.");
        assertThat(get("/transactions?min=50&max=10").body()).contains("The smallest amount is larger than the largest.");
        assertThat(get("/transactions?from=2026-10-31&to=2026-10-01").body()).contains("From is after To");
        assertThat(get("/transactions?scope=other").body()).contains("Scope: choose private or business.");
    }

    @Test
    void anUnknownAccountMatchesNothingAndAHugeSearchIsCut() throws Exception {
        assertThat(get("/transactions?account=999999").body()).contains("0 transactions").contains("No transactions match these filters.").doesNotContain("No transactions yet.");
        assertThat(get("/transactions?q=" + "x".repeat(5000)).statusCode()).isEqualTo(200);
    }

    // ----- one transaction and its note (issue #84)

    @Test
    void aTransactionHasItsOwnPageWithEveryFieldTheRawRecordAndAnEmptyNote() throws Exception {
        long account = accounts.addManual("Detail Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), -4321, "EUR",
                "Example Gym Detail", "NL53SHOP0000000103", "Membership August", TransactionStatus.BOOKED, "DETAIL-1", "raw record DETAIL-1")));
        long id = idOf(account, "DETAIL-1");

        String page = get("/transactions/" + id).body();

        assertThat(page).contains("Example Gym Detail").contains("Membership August").contains("− €43.21").contains("3 August 2026").contains("4 August 2026")
                .contains("Detail Account").contains("DETAIL-1").contains("NL53SHOP0000000103").contains("CSV import")
                .contains("raw record DETAIL-1").contains("<details class=\"raw\"").contains("First seen").contains("Last seen");
        assertThat(page).doesNotContain("Linked to").doesNotContain("Remove note").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page).contains("action=\"/transactions/" + id + "/note\"").contains("maxlength=\"1000\"");
        assertThat(get("/transactions").body()).as("the list links to it").contains("href=\"/transactions/" + id + "\"");
        assertThat(get("/transactions/99999999").statusCode()).isEqualTo(404);
        assertThat(post("/transactions/99999999/note", Map.of("note", "x")).statusCode()).isEqualTo(404);
    }

    @Test
    void aNoteIsAddedChangedAndRemovedOnThePageAndTheListShowsIt() throws Exception {
        long account = accounts.addManual("Note Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(booked(LocalDate.of(2026, 8, 3), -1000, "Example Gym Note", "Pass", "NOTE-1")));
        long id = idOf(account, "NOTE-1");

        HttpResponse<String> saved = post("/transactions/" + id + "/note", Map.of("note", "For the birthday"));
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/transactions/" + id);
        assertThat(get("/transactions/" + id).body()).contains("For the birthday").contains("Remove note");
        assertThat(get("/transactions?q=Example+Gym+Note").body()).contains("For the birthday");

        post("/transactions/" + id + "/note", Map.of("note", "Changed my mind"));
        assertThat(get("/transactions/" + id).body()).contains("Changed my mind").doesNotContain("For the birthday");

        assertThat(post("/transactions/" + id + "/note", Map.of("note", "")).statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + id).body()).doesNotContain("Changed my mind").doesNotContain("Remove note");
        assertThat(transactions.get(id).note()).isNull();
    }

    @Test
    void aNoteThatIsTooLongIsRefusedWithTheTextKeptAndTheOldNoteUnchanged() throws Exception {
        long account = accounts.addManual("Long Note Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(booked(LocalDate.of(2026, 8, 3), -1000, "Example Gym Long", "Pass", "LONG-1")));
        long id = idOf(account, "LONG-1");
        transactions.setNote(id, "Keep me");
        String tooLong = "n".repeat(1001);

        HttpResponse<String> refused = post("/transactions/" + id + "/note", Map.of("note", tooLong));

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("A note is at most 1000 characters. Nothing was saved.").contains(tooLong);
        assertThat(transactions.get(id).note()).isEqualTo("Keep me");
        assertThat(post("/transactions/" + id + "/note", Map.of("note", "n".repeat(1000))).statusCode()).isEqualTo(302);
    }

    @Test
    void aNoteSurvivesTheNextDeliveryOfTheSameTransaction() throws Exception {
        long account = accounts.addManual("Survive Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(booked(LocalDate.of(2026, 8, 3), -1000, "Example Gym Survive", "Pass", "SURV-1")));
        long id = idOf(account, "SURV-1");
        post("/transactions/" + id + "/note", Map.of("note", "Mine"));

        transactions.deliver(account, Source.CSV, List.of(booked(LocalDate.of(2026, 8, 3), -1000, "Example Gym Survive", "Pass, edited by the bank", "SURV-1")));

        assertThat(get("/transactions/" + id).body()).contains("Mine").contains("Pass, edited by the bank");
    }

    @Test
    void theTransactionPageLinksTheClosedReservationAndTheMatchedFixedCostAndOnlyThose() throws Exception {
        long account = accounts.addManual("Links Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate today = accounts.today();
        transactions.deliver(account, Source.CSV, List.of(
                booked(today, -4000, "Example Insurance Links", "Premium", "LINK-R"),
                new DeliveredTransaction(today, null, -10000, "EUR", "Example Landlord Links", "NL80SHOP0000000102", "Rent", TransactionStatus.BOOKED,
                        "LINK-F", "raw"),
                booked(today, -300, "Example Gym Links", "Nothing linked", "LINK-N")));
        long reservationTransaction = idOf(account, "LINK-R");
        long reservationId = reservations.create("Links insurance premium", Scope.PRIVATE, Money.eur(4000), today.plusDays(3), false, null).id();
        reservations.close(reservationId, reservationTransaction);
        long fixedCostId = fixedCosts.create("Links rent", Scope.PRIVATE, Money.eur(10000), Rhythm.MONTHLY, today, "Example Landlord Links",
                "NL80SHOP0000000102", null).id();
        fixedCosts.matchPayments();

        String reserved = get("/transactions/" + reservationTransaction).body();
        assertThat(reserved).contains("Linked to").contains("Closed reservation: Links insurance premium")
                .contains("href=\"/reservations#reservation-" + reservationId + "\"").doesNotContain("Matched to fixed cost");
        String matched = get("/transactions/" + idOf(account, "LINK-F")).body();
        assertThat(matched).contains("Matched to fixed cost Links rent, month " + finances.testing.ShownDates.month(java.time.YearMonth.from(today)))
                .contains("href=\"/fixed-costs/" + fixedCostId + "\"").doesNotContain("Closed reservation");
        assertThat(get("/transactions/" + idOf(account, "LINK-N")).body()).doesNotContain("Linked to");

        assertThat(get("/reservations").body()).contains("id=\"reservation-" + reservationId + "\"");
        assertThat(get("/fixed-costs").body()).contains("id=\"fixed-cost-" + fixedCostId + "\"");
    }

    @Test
    void aBackFilledOldTransactionShowsItsFixedCostAndMonth() throws Exception {
        long account = accounts.addManual("Backfill Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        LocalDate first = accounts.today().minusMonths(3);
        transactions.deliver(account, Source.CSV, List.of(
                new DeliveredTransaction(first, null, -7777, "EUR", "Example Telecom Backfill", "NL53SHOP0000000103", "Old charge",
                        TransactionStatus.BOOKED, "BACKFILL-1", "raw")));
        long fixedCostId = fixedCosts.create("Backfill telecom", Scope.PRIVATE, Money.eur(7777), Rhythm.MONTHLY, first,
                "Example Telecom Backfill", "NL53SHOP0000000103", null).id();

        String page = get("/transactions/" + idOf(account, "BACKFILL-1")).body();

        assertThat(page).contains("Matched to fixed cost Backfill telecom, month " + finances.testing.ShownDates.month(java.time.YearMonth.from(first)))
                .contains("href=\"/fixed-costs/" + fixedCostId + "\"");
    }

    @Test
    void theArchivedAccountsAreInTheAccountChoiceMarkedAsArchived() throws Exception {
        long id = accounts.addManual("Old Savings Choice", Scope.PRIVATE, Kind.SAVINGS, "").id();
        accounts.archive(id);

        assertThat(get("/transactions").body()).contains("Old Savings Choice (archived)");
    }

    // ----- transfers between own accounts (issue #96)

    @Autowired
    finances.accounts.TransferService transfers;

    @Test
    void aMoveBetweenOwnAccountsShowsAsATransferOnBothSidesCanBeFreedAndGivenBackToTheDashboard() throws Exception {
        long current = accounts.addManual("Move Current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000091").id();
        long savings = accounts.addManual("Move Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000092").id();
        transactions.deliver(current, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 8, 3), null, -10000, "EUR",
                "Sam Voorbeeld", "NL24XMPL0000000092", "Move to savings", TransactionStatus.BOOKED, "MOVE-OUT", "raw"),
                booked(LocalDate.of(2026, 8, 4), -1234, "Example Move Shop", "Plain payment", "MOVE-SHOP")));
        transactions.deliver(savings, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 8, 4), null, 10000, "EUR", "Sam Voorbeeld",
                null, "Move from current", TransactionStatus.BOOKED, "MOVE-IN", "raw")));
        transfers.recognise();
        long out = idOf(current, "MOVE-OUT");
        long in = idOf(savings, "MOVE-IN");
        long shop = idOf(current, "MOVE-SHOP");

        String list = get("/transactions?account=" + current).body();
        assertThat(list).contains("Transfer to Move Savings").contains("href=\"/transactions/" + in + "\"").contains("Plain payment");
        assertThat(get("/accounts/" + savings).body()).contains("Transfer from Move Current");
        String totals = get("/transactions?account=" + current + "&from=2026-08-01&to=2026-08-31").body();
        assertThat(totals).contains("Out: -€12.34").contains("1 transfer, not in the sums");
        assertThat(get("/transactions?account=" + current + "&category=transfers").body()).contains("Move to savings")
                .doesNotContain("Plain payment").doesNotContain("In: €");
        String notCategorised = get("/transactions?account=" + current + "&category=none").body();
        assertThat(notCategorised).contains("Plain payment").doesNotContain("Move to savings");
        assertThat(notCategorised).as("the filter says not categorised, as the reviews do (issue #444)").contains(">Not categorised</option>")
                .doesNotContain(">No category</option>");
        String detail = get("/transactions/" + out).body();
        assertThat(detail).contains("Not a transfer").contains("/transactions/" + out + "/transfer/not").doesNotContain("Choose the category yourself")
                .doesNotContain("Let the dashboard decide");

        assertThat(post("/transactions/" + out + "/transfer/not", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/transactions?account=" + current).body()).doesNotContain("Transfer to Move Savings");
        String freed = get("/transactions/" + in).body();
        assertThat(freed).contains("You said this is not a transfer.").contains("Let the dashboard decide").contains("Choose the category yourself");
        assertThat(summaryOf(freed)).as("a row marked not a transfer shows its category, not transfer words (issue #756)").contains("no category")
                .doesNotContain("Not a transfer").doesNotContain("by hand");

        assertThat(post("/transactions/" + in + "/transfer/undo", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/transactions?account=" + current).body()).contains("Transfer to Move Savings");
        assertThat(get("/transactions/" + shop).body()).contains("Mark as transfer").contains("/transactions/" + shop + "/transfer\"");
        assertThat(post("/transactions/" + shop + "/transfer", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + shop).body()).contains("Transfer, own account").contains("by hand").contains("Let the dashboard decide");
        HttpResponse<String> again = post("/transactions/" + shop + "/transfer", Map.of());
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(again.body()).contains("This is already a transfer. Nothing was saved.");
        assertThat(post("/transactions/" + shop + "/category", Map.of("category", "1")).body())
                .contains("A transfer between your own accounts has no category. Nothing was saved.");
        assertThat(post("/transactions/99999999/transfer", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/transactions/99999999/transfer/not", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/transactions/99999999/transfer/undo", Map.of()).statusCode()).isEqualTo(404);
    }

    // ----- the rule offered after a hand choice and a transaction left out of the review inbox (issue #92)

    private long categoryByName(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private static DeliveredTransaction bookedWithout(String iban, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(LocalDate.of(2026, 10, 10), null, cents, "EUR", counterparty, iban, description, TransactionStatus.BOOKED,
                reference, "raw");
    }

    @Test
    void afterAHandChoiceTheTransactionPageOffersAPrefilledRuleWithItsCountAndOnlyThen() throws Exception {
        long account = accounts.addManual("Offer Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(
                bookedWithout(null, -1234, "Offer Shop", "first", "OF-1"),
                bookedWithout(null, -500, "Offer Shop", "second", "OF-2"),
                bookedWithout("NL10SHOP0000000101", -700, "Offer Energy", "third", "OF-3")));
        categories.categoriseNew();
        long first = idOf(account, "OF-1");
        long groceries = categoryByName("Groceries");

        HttpResponse<String> chosen = post("/transactions/" + first + "/category", Map.of("category", String.valueOf(groceries)));
        assertThat(chosen.statusCode()).isEqualTo(302);
        assertThat(chosen.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + first + "?offer=1#category");

        String page = get("/transactions/" + first + "?offer=1").body();
        assertThat(page).contains("Remember this as a rule?").contains("the category Groceries").contains("value=\"Offer Shop\"")
                .contains("It would also catch 1 other transaction in the review inbox").contains("value=\"check\"").contains("value=\"save\"")
                .contains("action=\"/review/rule\"");
        assertThat(get("/transactions/" + first).body()).doesNotContain("Remember this as a rule?");

        long third = idOf(account, "OF-3");
        categories.setHand(third, categoryByName("Energy"));
        assertThat(get("/transactions/" + third + "?offer=1").body()).contains("value=\"NL10SHOP0000000101\"").contains("name=\"direction\"")
                .contains("<option value=\"out\" selected=\"selected\"");
        long second = idOf(account, "OF-2");
        assertThat(get("/transactions/" + second + "?offer=1").body()).doesNotContain("Remember this as a rule?");
    }

    @Test
    void aTransactionLeftOutOfTheReviewInboxShowsItAndCanBePutBack() throws Exception {
        long account = accounts.addManual("Left Out Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, -1234, "Leftout Shop", "left out", "LO-1")));
        long id = idOf(account, "LO-1");
        assertThat(get("/transactions/" + id).body()).doesNotContain("Left out of the review inbox");

        categories.skip(id);

        assertThat(get("/transactions/" + id).body()).contains("Left out of the review inbox").contains("Put back in the review inbox")
                .contains("action=\"/transactions/" + id + "/skip/remove\"");
        HttpResponse<String> back = post("/transactions/" + id + "/skip/remove", Map.of());
        assertThat(back.statusCode()).isEqualTo(302);
        assertThat(categories.skipped(id)).isFalse();
        assertThat(get("/transactions/" + id).body()).doesNotContain("Left out of the review inbox");
        assertThat(post("/transactions/999999/skip/remove", Map.of()).statusCode()).isEqualTo(404);
    }

    @Test
    void choosingNoCategoryByHandShowsItAndTheChoiceCanBeRemoved() throws Exception {
        long account = accounts.addManual("No Category Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, -1234, "Nocat Shop", "no category", "NC-1")));
        categories.categoriseNew();
        long id = idOf(account, "NC-1");
        String before = get("/transactions/" + id).body();
        assertThat(before).contains("<option value=\"none\"").contains("No category (rules leave it alone)")
                .doesNotContain("Remove my choice and use the rules");

        HttpResponse<String> chosen = post("/transactions/" + id + "/category", Map.of("category", "none"));

        assertThat(chosen.statusCode()).isEqualTo(302);
        assertThat(chosen.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + id + "#category");
        String page = get("/transactions/" + id).body();
        assertThat(page).contains("No category").contains("chosen by you").contains("Remove my choice and use the rules")
                .contains("<option value=\"none\" selected=\"selected\"");
        assertThat(post("/transactions/" + id + "/category", Map.of("category", "abc")).body()).contains("Category: choose a category. Nothing was saved.");
        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.NONE_BY_HAND);

        assertThat(post("/transactions/" + id + "/category/remove", Map.of()).statusCode()).isEqualTo(302);

        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.NONE);
        assertThat(get("/transactions/" + id).body()).doesNotContain("chosen by you");
        assertThat(post("/transactions/99999999/category", Map.of("category", "none")).statusCode()).isEqualTo(404);
    }

    // ----- the table and the transaction page in the new style (issue #308)

    @Test
    void aCategorisedRowHasADotOfItsColourBesideTheNameAndOtherRowsHaveNone() throws Exception {
        long account = accounts.addManual("Dot Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, -1234, "Corner Grocery", "dot one", "DOT-1"),
                bookedWithout(null, -500, "Example Gym", "dot two", "DOT-2")));
        long groceries = categoryByName("Groceries");
        categories.setHand(idOf(account, "DOT-1"), groceries);

        String whole = get("/transactions?account=" + account).body();
        String page = whole.substring(whole.indexOf("<table"), whole.indexOf("</table>")); // the dialog under it has a dot per category

        String colour = finances.categories.CategoryColour.cssClass(groceries);
        assertThat(page).containsOnlyOnce("class=\"dot " + colour + "\" aria-hidden=\"true\"").doesNotContain("style=\"");
        int dot = page.indexOf("class=\"dot " + colour);
        assertThat(page.indexOf(">Groceries<", dot)).as("the name sits beside the dot").isGreaterThan(dot).isLessThan(dot + 400);
        assertThat(page).contains("\u26a0 no category");
    }

    @Test
    void theFilterPanelKeepsEveryFieldAndOpensOnlyForAFilterThatCannotBeRead() throws Exception {
        String closed = get("/transactions").body();
        String open = get("/transactions?direction=out").body();

        for (String field : List.of("q", "scope", "from", "to", "direction", "category", "min", "max")) {
            assertThat(closed).contains("id=\"" + field + "\" name=\"" + field + "\"");
        }
        // The account is a group of boxes since issue #136: one name, one box per account.
        assertThat(closed).contains("<legend>Accounts</legend>").contains("type=\"checkbox\" name=\"account\"");
        assertThat(closed).contains("<details class=\"filters\">").doesNotContain("<details class=\"filters\" open");
        assertThat(open).as("a filter in use is a pill above the rows, the panel stays folded").contains("<details class=\"filters\">")
                .containsPattern("<a class=\"tag\" href=\"/transactions\"><span>outgoing</span>").contains(", take this filter off");
        assertThat(get("/transactions?direction=sideways").body()).as("the field to correct is in view").contains("<details class=\"filters\" open=\"open\">");
        assertThat(open).containsOnlyOnce("action=\"/transactions/export\"").containsOnlyOnce("name=\"direction\" value=\"out\"");
    }

    @Test
    void theTransactionPageLeadsWithTheAmountThenCategoryNoteTransferAndSplitAndFoldsTheTechnicalFields() throws Exception {
        long account = accounts.addManual("Order Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), -4321, "EUR",
                "Example Gym Order", "NL53SHOP0000000103", "Membership", TransactionStatus.BOOKED, "ORDER-1", "raw record ORDER-1")));
        long id = idOf(account, "ORDER-1");

        String page = get("/transactions/" + id).body();

        int amount = page.indexOf("− €43.21");
        int category = page.indexOf("id=\"category\"");
        int note = page.indexOf("action=\"/transactions/" + id + "/note\"");
        int transfer = page.indexOf("id=\"transfer\"");
        int split = page.indexOf("id=\"split\"");
        int details = page.indexOf("<details class=\"details\">");
        assertThat(page.indexOf("Example Gym Order")).isLessThan(amount);
        assertThat(List.of(amount, category, note, transfer, split, details)).isSorted().doesNotContain(-1);
        String folded = page.substring(details);
        assertThat(folded).contains("4 August 2026").contains("ORDER-1").contains("First seen").contains("Last seen").contains("NL53SHOP0000000103")
                .contains("<details class=\"raw\"").contains("raw record ORDER-1");
        String top = page.substring(0, details);
        assertThat(top).contains("3 August 2026").contains("Order Account").contains("booked").doesNotContain("raw record ORDER-1")
                .doesNotContain("NL53SHOP0000000103").doesNotContain("First seen");
    }

    // ----- the transaction page says first what it is (issue #756)

    /** The part of the page between the back link and the first form: who, what, the amount and the category must all be in it. */
    private static String summaryOf(String page) {
        int back = page.indexOf("class=\"back-link\"");
        int form = page.indexOf("<form");
        int category = page.indexOf("id=\"category\"");
        assertThat(back).isNotNegative();
        assertThat(back).isLessThan(form).isLessThan(category);
        return page.substring(back, Math.min(form, category));
    }

    @Test
    void theSummaryHoldsWhoWhatTheAmountAndTheCategoryBeforeAnyForm() throws Exception {
        long account = accounts.addManual("Summary Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(
                new DeliveredTransaction(LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), -2900, "EUR", "Example Gym Summary", "NL53SHOP0000000103", "Membership summary",
                        TransactionStatus.BOOKED, "SUM-1", "raw SUM-1"),
                new DeliveredTransaction(LocalDate.of(2026, 8, 5), LocalDate.of(2026, 8, 5), -1200, "EUR", "Example Telecom Summary", "NL80SHOP0000000102", "Plan summary",
                        TransactionStatus.BOOKED, "SUM-2", "raw SUM-2")));
        long categorised = idOf(account, "SUM-1");
        long plain = idOf(account, "SUM-2");
        categories.setHand(categorised, categoryByName("Groceries"));

        String withCategory = summaryOf(get("/transactions/" + categorised).body());
        String withoutCategory = summaryOf(get("/transactions/" + plain).body());

        assertThat(withCategory).contains("Example Gym Summary").contains("Membership summary").contains("− €29.00").contains("Groceries")
                .contains("3 August 2026").contains("Summary Account").contains("booked").doesNotContain("tag warn");
        assertThat(withoutCategory).contains("Example Telecom Summary").contains("Plan summary").contains("− €12.00").contains("tag warn").contains("no category")
                .contains("5 August 2026").contains("Summary Account");
    }

    @Test
    void aRowWithoutACounterpartyOrDescriptionShowsTheNoCounterpartyHeadingAndNoEmptyParagraph() throws Exception {
        long account = accounts.addManual("Bare Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, -500, null, null, "BARE-1")));
        long id = idOf(account, "BARE-1");

        try {
            String page = get("/transactions/" + id).body();

            assertThat(summaryOf(page)).contains("(no counterparty)").doesNotContain("<p class=\"transaction-what\"");
        } finally {
            // The test database is shared by the class: a row without a counterparty left in the list would show "(no counterparty)"
            // on /transactions in a test that asserts the list has none (aCardPaymentShowsItsMerchantInTheLists…).
            jdbc.sql("delete from transactions where id = ?").param(id).update();
        }
    }

    @Test
    void theTransactionPageIsOneNarrowPageWithOneHeadingAndACardPerSection() throws Exception {
        long id = groceryPayment("CARD-1");

        String page = get("/transactions/" + id).body();

        assertThat(page).contains("<main id=\"content\" class=\"narrow transaction-page\">");
        assertThat(page.split("<h1", -1)).hasSize(2);
        for (String section : List.of("transaction-summary", "category", "transaction-note", "transfer", "split")) {
            assertThat(page).contains("<section id=\"" + section + "\" class=\"card");
        }
        assertThat(page).doesNotContain("class=\"secondary\"");
        assertThat(Files.readString(Path.of("src/main/resources/templates/transaction.html"))).doesNotContain("class=\"secondary\"").doesNotContain("style=\"");
    }

    @Test
    void theBackLinkKeepsTheFiltersAndTheToDoCard() throws Exception {
        long id = groceryPayment("BACK-1");

        String filtered = get("/transactions/" + id + "?back=q%3Dcapybara%26sort%3Damount%26order%3Dasc").body();
        String fromToDo = get("/transactions/" + id + "?from=todo&at=3").body();

        assertThat(filtered).contains("class=\"back-link\" href=\"/transactions?q=capybara&amp;sort=amount&amp;order=asc\"").contains("Back to the list");
        assertThat(fromToDo).contains("class=\"back-link\" href=\"/review?view=one&amp;at=3\"").contains("Back to To do");
    }

    // ----- splitting a transaction over several categories (issue #99)

    /** Posts a form whose fields repeat, as the rows of the split form do: pairs of name and value. */
    private HttpResponse<String> postPairs(String path, String... pairs) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            body.append(body.isEmpty() ? "" : "&").append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private long splitAccount;

    private long groceryPayment(String reference) {
        splitAccount = accounts.addManual("Split Account " + reference, Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(splitAccount, Source.CSV, List.of(bookedWithout(null, -10000, "Corner Grocery", "Big shop " + reference, reference)));
        return idOf(splitAccount, reference);
    }

    private HttpResponse<String> postSplit(long id, String firstAmount, String secondAmount) throws Exception {
        return postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Groceries")), "amount", firstAmount, "note", "food",
                "category", String.valueOf(categoryByName("Shopping")), "amount", secondAmount, "note", "",
                "category", String.valueOf(categoryByName("Eating out")), "amount", "", "note", "",
                "category", "", "amount", "", "note", "");
    }

    @Test
    void theSplitFormShowsThreeRowsAndMorePartsAddsOneUpToTen() throws Exception {
        long id = groceryPayment("SP-1");

        String page = get("/transactions/" + id + "/split").body();

        assertThat(page).contains("Split this transaction").contains("name=\"viewport\"").contains("action=\"/transactions/" + id + "/split\"");
        assertThat(page.split("name=\"amount\"", -1)).hasSize(4);
        assertThat(get("/transactions/" + id + "/split?rows=4").body().split("name=\"amount\"", -1)).hasSize(5);
        assertThat(get("/transactions/" + id + "/split?rows=99").body().split("name=\"amount\"", -1)).hasSize(11);
        assertThat(get("/transactions/" + id + "/split?rows=-4").body().split("name=\"amount\"", -1)).hasSize(4);
        assertThat(page).contains("formmethod=\"get\"").contains("More parts");
        assertThat(get("/transactions/999999/split").statusCode()).isEqualTo(404);
    }

    @Test
    void theMorePartsButtonKeepsWhatWasTypedAndAddsARow() throws Exception {
        long id = groceryPayment("SP-2");

        String page = get("/transactions/" + id + "/split?rows=4&category=" + categoryByName("Groceries") + "&amount=12.34&note=bread&category=&amount=&note=")
                .body();

        assertThat(page).contains("value=\"12.34\"").contains("value=\"bread\"");
        assertThat(page.split("name=\"amount\"", -1)).hasSize(5);
    }

    @Test
    void aSplitIsSavedAndShownOnThePageInTheListAndInEachCategoryTotal() throws Exception {
        long id = groceryPayment("SP-3");

        HttpResponse<String> saved = postSplit(id, "60.00", "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + id + "#split");
        String page = get("/transactions/" + id).body();
        assertThat(page).contains("− €60.00").contains("− €30.00").contains("− €10.00").contains("food").contains("Edit split")
                .contains("Remove split").contains("action=\"/transactions/" + id + "/split/remove\"");
        assertThat(page).doesNotContain("was made for");
        String list = get("/accounts/" + splitAccount).body();
        assertThat(list).contains(">Split<").doesNotContain("check split").contains("\u2212 \u20ac100.00");
        String groceries = get("/transactions?account=" + splitAccount + "&category=" + categoryByName("Groceries")).body();
        assertThat(groceries).contains("Big shop SP-3").contains("Out: -€60.00");
        assertThat(get("/transactions?account=" + splitAccount + "&category=" + categoryByName("Shopping")).body()).contains("Out: -€30.00");
        assertThat(get("/transactions?account=" + splitAccount + "&category=" + categoryByName("Eating out")).body()).contains("Out: -€10.00");
        assertThat(get("/transactions?category=none&account=" + splitAccount).body()).doesNotContain("Big shop SP-3");
        assertThat(get("/transactions?account=" + splitAccount).body()).contains("Big shop SP-3").contains("\u2212 \u20ac100.00");
    }

    @Test
    void aRefusedSplitShowsTheFormAgainWithWhatWasTypedTheDifferenceAndStoresNothing() throws Exception {
        long id = groceryPayment("SP-4");

        HttpResponse<String> refused = postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Groceries")), "amount", "60.00", "note", "keep me",
                "category", String.valueOf(categoryByName("Shopping")), "amount", "39.99", "note", "",
                "category", "", "amount", "", "note", "");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("role=\"alert\"").contains("€0.01").contains("value=\"60.00\"").contains("value=\"keep me\"")
                .contains("Nothing was saved");
        assertThat(categories.split(id)).isEmpty();
        HttpResponse<String> minus = postSplit(id, "-60.00", "40.00");
        assertThat(minus.statusCode()).isEqualTo(200);
        assertThat(categories.split(id)).isEmpty();
        assertThat(postSplit(999999, "60.00", "40.00").statusCode()).isEqualTo(404);
    }

    @Test
    void aSplitIsEditedWithItsPartsPrefilledAndRemovedWhichBringsBackTheEarlierCategory() throws Exception {
        long id = groceryPayment("SP-5");
        categories.setHand(id, categoryByName("Energy"));
        postSplit(id, "60.00", "30.00");

        String edit = get("/transactions/" + id + "/split").body();
        assertThat(edit).contains("value=\"60.00\"").contains("value=\"30.00\"").contains("value=\"10.00\"");
        assertThat(edit.split("name=\"amount\"", -1)).hasSize(5);
        assertThat(postSplit(id, "70.00", "20.00").statusCode()).isEqualTo(302);
        assertThat(categories.split(id).orElseThrow().parts()).hasSize(3);

        HttpResponse<String> removed = post("/transactions/" + id + "/split/remove", Map.of());

        assertThat(removed.statusCode()).isEqualTo(302);
        assertThat(categories.split(id)).isEmpty();
        assertThat(get("/transactions/" + id).body()).contains("Energy").contains("Split this transaction").doesNotContain("Remove split");
        assertThat(post("/transactions/999999/split/remove", Map.of()).statusCode()).isEqualTo(404);
    }

    @Test
    void whenTheAmountChangesTheListAndThePageSayCheckSplitUntilItIsSavedAgain() throws Exception {
        long id = groceryPayment("SP-6");
        postSplit(id, "60.00", "30.00");
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(id).update();

        assertThat(get("/accounts/" + splitAccount).body()).contains("check split");
        String page = get("/transactions/" + id).body();
        assertThat(page).contains("was made for").contains("-€100.00").contains("-€100.50");

        assertThat(postSplit(id, "60.00", "30.00").statusCode()).isEqualTo(302);

        assertThat(get("/accounts/" + splitAccount).body()).doesNotContain("check split");
        assertThat(get("/transactions/" + id).body()).doesNotContain("was made for");
    }

    @Test
    void aFlaggedSplitOnAnArchivedAccountStillShowsItsDeliveryAge() throws Exception {
        long changed = groceryPayment("SP-AR1");
        postSplit(changed, "60.00", "30.00");
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(changed).update();
        accounts.archive(splitAccount);

        String list = get("/splits/review").body();

        assertThat(list).contains("id=\"split-" + changed + "\"").contains("id=\"split-review-ages\"");
        String ages = list.substring(list.indexOf("id=\"split-review-ages\""));
        assertThat(ages).contains("Split Account SP-AR1");
    }

    @Test
    void theSplitReviewListShowsEverySplitWhoseAmountChangedAndTheOverviewSaysSoUntilTheyAreSavedAgain() throws Exception {
        assertThat(get("/splits/review").body()).contains("No split needs checking.").doesNotContain("split-review-ages");
        assertThat(get("/").body()).doesNotContain("id=\"split-review\"");
        long changed = groceryPayment("SP-R1");
        long same = groceryPayment("SP-R2");
        postSplit(changed, "60.00", "30.00");
        postSplit(same, "60.00", "30.00");
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(changed).update();

        String list = get("/splits/review").body();

        assertThat(list).contains("id=\"split-" + changed + "\"").doesNotContain("id=\"split-" + same + "\"").contains("Made for -€100.00, now -€100.50")
                .contains("href=\"/transactions/" + changed + "#split\"").contains("Transactions delivered");
        assertThat(get("/").body()).contains("id=\"split-review\"").contains("1 split needs checking").contains("href=\"/splits/review\"")
                .doesNotContain("Nothing needs you");

        assertThat(postSplit(changed, "60.00", "30.00").statusCode()).isEqualTo(302);

        assertThat(get("/splits/review").body()).contains("No split needs checking.");
        assertThat(get("/").body()).doesNotContain("id=\"split-review\"");
    }

    @Test
    void toDoLinksTheSplitReviewOnBothViewsWhileASplitNeedsChecking() throws Exception {
        long before = categories.splitReviewCount(); // the pages share one database, so count from what other tests left
        long first = groceryPayment("SP-TD1");
        long second = groceryPayment("SP-TD2");
        postSplit(first, "60.00", "30.00");
        postSplit(second, "60.00", "30.00");
        assertThat(categories.splitReviewCount()).isEqualTo(before);
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(first).update();

        for (String path : List.of("/review?view=one", "/review?view=list")) {
            assertThat(get(path).body()).as(path).contains("href=\"/splits/review\"").contains((before + 1) + " split" + (before + 1 == 1 ? " needs" : "s need") + " checking");
        }
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(second).update();

        for (String path : List.of("/review?view=one", "/review?view=list")) {
            assertThat(get(path).body()).as(path).contains((before + 2) + " splits need checking");
        }
        postSplit(first, "60.00", "30.00");
        postSplit(second, "60.00", "30.00");
        assertThat(categories.splitReviewCount()).isEqualTo(before);
        if (before == 0) {
            for (String path : List.of("/review?view=one", "/review?view=list")) {
                assertThat(get(path).body()).as(path).doesNotContain("/splits/review");
            }
        }
    }

    @Test
    void theSplitReviewIsADetailPageOfToDoWithABackLink() throws Exception {
        String page = get("/splits/review").body();

        assertThat(page).contains("href=\"/review\" aria-current=\"page\"").doesNotContain("href=\"/transactions\" aria-current")
                .contains("class=\"back-link\"");
        assertThat(page.split("aria-current=\"page\"", -1).length - 1).isLessThanOrEqualTo(1);
        assertThat(page).contains("class=\"back-link\" href=\"/review\"");
    }

    @Test
    void aTransactionOfZeroOffersNoSplitForm() throws Exception {
        long account = accounts.addManual("Zero Split Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, 0, "Example Gym", "free", "SP-0")));
        long id = idOf(account, "SP-0");

        String page = get("/transactions/" + id + "/split").body();

        assertThat(page).contains("cannot be split").doesNotContain("name=\"amount\"");
    }

    @Test
    void theSplitPageFitsAPhoneAndSupportsDarkMode() throws Exception {
        long id = groceryPayment("SP-7");

        assertThat(get("/transactions/" + id + "/split").body()).contains("name=\"color-scheme\"").contains("class=\"card split-form\"");
        assertThat(get("/app.css").body()).contains(".split");
    }

    // ----- the CSV export (issue #103)

    private HttpResponse<String> postExport(Map<String, String> form, String... headers) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/transactions/export"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.header(headers[0], headers[1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void twoExportRows() {
        long id = accounts.addManual("Export Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(
                booked(LocalDate.of(2026, 10, 3), -1234, "Corner Grocery", "Weekly groceries", "E1"),
                booked(LocalDate.of(2026, 10, 4), -2000, "Example Gym", "Membership", "E2")));
    }

    @Test
    void theExportIsACsvAttachmentOfOnlyTheRowsTheFilterListsAndIsNeverCached() throws Exception {
        twoExportRows();

        HttpResponse<String> response = postExport(Map.of("q", "Corner"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("text/csv;charset=UTF-8");
        assertThat(response.headers().firstValue("Content-Disposition")).hasValue("attachment; filename=\"transactions-" + accounts.today() + ".csv\"");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(response.body()).contains("Corner Grocery").contains("-12.34,-1234,EUR").doesNotContain("Example Gym");
    }

    @Test
    void theExportOfARowMarkedNoCategoryByHandHasNoCategoryEvenWhenARuleMatches() throws Exception {
        long id = accounts.addManual("Export Nocat Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 3), -1234, "Nocat Export Shop", "Weekly", "NX1")));
        categories.addRule(new CategoryService.RuleInput("nocat export shop", null, null, null, null, null, categoryByName("Groceries")));
        categories.categoriseNew();
        assertThat(postExport(Map.of("q", "Nocat Export")).body()).contains("Groceries");

        categories.setNone(idOf(id, "NX1"));

        assertThat(postExport(Map.of("q", "Nocat Export")).body()).contains("Nocat Export Shop").doesNotContain("Groceries");
    }

    @Test
    void theCategoryOptionNoCategoryIsNotOfferedOnATransfer() throws Exception {
        long id = accounts.addManual("Transfer Option Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(booked(LocalDate.of(2026, 10, 3), -1234, "Transfer Option Shop", "Move", "TO1")));
        long tx = idOf(id, "TO1");
        categories.categoriseNew();
        assertThat(get("/transactions/" + tx).body()).contains("No category (rules leave it alone)");

        assertThat(post("/transactions/" + tx + "/transfer", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/transactions/" + tx).body()).doesNotContain("No category (rules leave it alone)");
    }

    @Test
    void anExportWithAFilterThatCannotBeReadWritesNoFileAndSendsYouBackToThePage() throws Exception {
        twoExportRows();

        HttpResponse<String> response = postExport(Map.of("from", "2026-13-01"));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElse("")).endsWith("/transactions?from=2026-13-01");
        assertThat(response.headers().firstValue("Content-Type").orElse("")).doesNotContain("csv");
    }

    @Test
    void aPageOfAnotherSiteCannotStartAnExportAndAGetDoesNotReturnACsv() throws Exception {
        twoExportRows();

        assertThat(postExport(Map.of(), "Sec-Fetch-Site", "cross-site").statusCode()).isEqualTo(403);
        HttpResponse<String> get = get("/transactions/export");
        assertThat(get.headers().firstValue("Content-Type").orElse("")).doesNotContain("csv");
        assertThat(get.body()).doesNotContain("booking_date");
    }

    @Test
    void thePageOffersTheExportWithTheTypedFilterAndNotWhenTheFilterIsInvalid() throws Exception {
        String valid = get("/transactions?q=Corner&account=&from=2026-10-01").body();
        String invalid = get("/transactions?from=2026-13-01").body();

        assertThat(valid).contains("Export to CSV").contains("action=\"/transactions/export\"")
                .contains("name=\"q\" value=\"Corner\"").contains("name=\"from\" value=\"2026-10-01\"");
        assertThat(invalid).doesNotContain("Export to CSV");
    }

    // ----- marking a part of a split as advanced for a person (issue #156)

    private long dinnerOf(String reference) {
        splitAccount = accounts.addManual("Dinner Account " + reference, Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(splitAccount, Source.CSV, List.of(bookedWithout(null, -9000, "Corner Grocery", "Dinner for three " + reference, reference)));
        return idOf(splitAccount, reference);
    }

    private HttpResponse<String> postDinner(long id, String robin, String alex) throws Exception {
        return postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Eating out")), "person", "", "amount", "30.00", "note", "",
                "category", "", "person", robin, "amount", "30.00", "note", "my share of the cake",
                "category", "", "person", alex, "amount", "", "note", "",
                "category", "", "person", "", "amount", "", "note", "");
    }

    // ----- a way out for a transfer row whose hidden choice blocks (issue #503)

    @Test
    void aTransferRowShowsAHiddenChoiceOfTheOtherScopeWithAWayToRemoveItAndFreeingItListsTheBlockingRowWithALink() throws Exception {
        long account = accounts.addManual("Hidden Current", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(account, Source.CSV, List.of(bookedWithout(null, -5000, "Sam Voorbeeld", "Move out", "HID-1"),
                bookedWithout(null, -700, "Corner Grocery", "Plain", "HID-2")));
        long row = idOf(account, "HID-1");
        long plain = idOf(account, "HID-2");
        // A choice of the business scope under a row of a private account: it can only arise from before the rows became a transfer (issue #531).
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-11-01T10:00:00Z')")
                .params(row, categoryByName("Business costs")).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-11-01T10:00:00Z')")
                .params(plain, categoryByName("Groceries")).update();
        assertThat(post("/transactions/" + row + "/transfer", Map.of()).statusCode()).isEqualTo(302);
        assertThat(post("/transactions/" + plain + "/transfer", Map.of()).statusCode()).isEqualTo(302);

        String page = get("/transactions/" + row).body();
        assertThat(page).contains("Business costs").contains("You chose this category before the transaction became a transfer")
                .contains("action=\"/transactions/" + row + "/category/remove\"");
        String fine = get("/transactions/" + plain).body();
        assertThat(fine).as("a choice of the account's own scope stays hidden").doesNotContain("You chose this category before");
        HttpResponse<String> refused = post("/transactions/" + row + "/transfer/not", Map.of());
        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("Open the transactions listed below").contains("class=\"list transfer-blocking\"")
                .contains("href=\"/transactions/" + row + "\"").contains("Sam Voorbeeld");

        assertThat(post("/transactions/" + row + "/category/remove", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/transactions/" + row).body()).doesNotContain("You chose this category before");
        assertThat(post("/transactions/" + row + "/transfer/not", Map.of()).statusCode()).isEqualTo(302);
    }

    @Test
    void theSplitFormOffersNoCategoryInEveryRowAndAPartWithoutACategoryIsSavedShownAndFilteredUnderNoCategory() throws Exception {
        long id = groceryPayment("SP-NC");

        String form = get("/transactions/" + id + "/split").body();
        assertThat(form.split("<option value=\"none\"", -1)).as("one No category choice per row").hasSize(4);
        assertThat(form).contains("A part can also be No category");

        HttpResponse<String> saved = postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Groceries")), "amount", "60.00", "note", "food",
                "category", "none", "amount", "25.00", "note", "cash",
                "category", "none", "amount", "", "note", "",
                "category", "", "amount", "", "note", "");

        assertThat(saved.statusCode()).isEqualTo(302);
        String page = get("/transactions/" + id).body();
        assertThat(page).contains("− €60.00").contains("− €25.00").contains("− €15.00").contains("cash").contains("No category");
        String edit = get("/transactions/" + id + "/split").body();
        assertThat(edit.split("<option value=\"none\" selected", -1)).as("the two parts come back selected").hasSize(3);
        String none = get("/transactions?category=none&account=" + splitAccount).body();
        assertThat(none).contains("Big shop SP-NC").contains("Out: -€40.00");
        assertThat(get("/transactions?account=" + splitAccount + "&category=" + categoryByName("Groceries")).body()).contains("Out: -€60.00");
        assertThat(postPairs("/transactions/" + id + "/split/remove").statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + id).body()).doesNotContain("− €25.00");
    }

    @Test
    void theSplitFormHasAnAdvancedForFieldPerRowAndSaysWhatItIsFor() throws Exception {
        long id = dinnerOf("AD-1");

        String page = get("/transactions/" + id + "/split").body();

        assertThat(page.split("name=\"person\"", -1)).hasSize(4);
        assertThat(page).contains("Advanced for someone else, part 1: their name").contains("maxlength=\"100\"").contains("not your spending")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");
        assertThat(get("/transactions/" + id + "/split?rows=99").body().split("name=\"person\"", -1)).hasSize(11);
    }

    @Test
    void aPersonPostedWithTheSplitIsStoredAsAnAdvanceAndTheTransactionPageShowsIt() throws Exception {
        long id = dinnerOf("AD-2");

        HttpResponse<String> saved = postDinner(id, "Robin Example", "Alex Sample");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + id + "#split");
        assertThat(categories.split(id).orElseThrow().advances()).extracting(finances.categories.Split.AdvancePart::person)
                .containsExactly("Robin Example", "Alex Sample");
        String page = get("/transactions/" + id).body();
        assertThat(page).contains("Advanced for Robin Example").contains("Advanced for Alex Sample").contains("Still owed: €30.00")
                .contains("my share of the cake").contains("Eating out").contains("Edit split").contains("Remove split");
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(get("/transactions/" + id + "/split").body()).contains("value=\"Robin Example\"").contains("value=\"Alex Sample\"")
                .contains("value=\"my share of the cake\"");
    }

    @Test
    void aRefusedFormShowsAgainWithWhatWasTypedIncludingTheNamesAndStoresNothing() throws Exception {
        long id = dinnerOf("AD-3");

        HttpResponse<String> refused = postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Eating out")), "person", "", "amount", "30.00", "note", "",
                "category", "", "person", "Robin Example", "amount", "30.00", "note", "keep me",
                "category", "", "person", "Alex Sample", "amount", "29.99", "note", "");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("role=\"alert\"").contains("€0.01").contains("value=\"Robin Example\"").contains("value=\"Alex Sample\"")
                .contains("value=\"keep me\"").contains("Nothing was saved");
        assertThat(categories.split(id)).isEmpty();
        HttpResponse<String> both = postPairs("/transactions/" + id + "/split",
                "category", String.valueOf(categoryByName("Eating out")), "person", "Robin Example", "amount", "30.00", "note", "",
                "category", String.valueOf(categoryByName("Shopping")), "person", "", "amount", "", "note", "");
        assertThat(both.body()).contains("not both").contains("value=\"Robin Example\"");
        assertThat(categories.split(id)).isEmpty();
    }

    @Test
    void anAdvanceOnAnIncomingTransactionIsRefusedOnThePage() throws Exception {
        splitAccount = accounts.addManual("Incoming Account AD-4", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(splitAccount, Source.CSV, List.of(bookedWithout(null, 9000, "Example Client BV", "Incoming AD-4", "AD-4")));
        long id = idOf(splitAccount, "AD-4");

        HttpResponse<String> refused = postDinner(id, "Robin Example", "Alex Sample");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("only on money that went out").contains("value=\"Robin Example\"");
        assertThat(categories.split(id)).isEmpty();
        assertThat(get("/transactions/" + id + "/split").body()).doesNotContain("not your spending");
    }

    @Test
    void aSplitWithASettledAdvanceShowsItIsLockedAndTheRemoveIsRefusedWithAMessage() throws Exception {
        long id = dinnerOf("AD-5");
        postDinner(id, "Robin Example", "Alex Sample");
        transactions.deliver(splitAccount, Source.CSV, List.of(bookedWithout("NL80SHOP0000000102", 3000, "Robin Example", "Back AD-5", "AD-5-back")));
        long back = idOf(splitAccount, "AD-5-back");
        long robin = categories.split(id).orElseThrow().advances().getFirst().id();
        assertThat(post("/transactions/" + back + "/payback", Map.of("advance", String.valueOf(robin), "amount", "30.00")).statusCode()).isEqualTo(302);

        String page = get("/transactions/" + id).body();

        assertThat(page).contains("unlink it first").contains("Paid back").doesNotContain("Edit split").doesNotContain("Remove split");
        HttpResponse<String> removed = post("/transactions/" + id + "/split/remove", Map.of());
        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(removed.body()).contains("Unlink it first").contains("Advanced for Robin Example");
        assertThat(categories.split(id)).isPresent();
        assertThat(postDinner(id, "Robin Example", "Alex Sample").body()).contains("Unlink it first");
    }

    // ----- back to To do after a split or a transfer mark (issue #744)

    /** A form post with the body as written. */
    private HttpResponse<String> postRaw(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String locationOf(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    @Test
    void aSplitSavedFromToDoReturnsToTheCardAtTheSamePositionAndOtherwiseStaysOnThePage() throws Exception {
        long id = groceryPayment("TD-1");
        String parts = "category=" + categoryByName("Groceries") + "&amount=60.00&note=&category=" + categoryByName("Shopping") + "&amount=40.00&note=";

        HttpResponse<String> other = postRaw("/transactions/" + id + "/split", parts + "&from=other&at=3");
        assertThat(locationOf(other)).as("another marker changes nothing").endsWith("/transactions/" + id + "#split");
        categories.removeSplit(id);
        HttpResponse<String> plain = postRaw("/transactions/" + id + "/split", parts + "&at=3");
        assertThat(locationOf(plain)).endsWith("/transactions/" + id + "#split");
        categories.removeSplit(id);

        HttpResponse<String> fromToDo = postRaw("/transactions/" + id + "/split", parts + "&from=todo&at=3");

        assertThat(fromToDo.statusCode()).isEqualTo(302);
        assertThat(locationOf(fromToDo)).endsWith("/review?view=one&at=3&done=" + id);
        categories.removeSplit(id);
        assertThat(locationOf(postRaw("/transactions/" + id + "/split", parts + "&from=todo&at=abc"))).endsWith("/review?view=one&at=0&done=" + id);
        categories.removeSplit(id);
        assertThat(locationOf(postRaw("/transactions/" + id + "/split", parts + "&from=todo&at=-4"))).endsWith("/review?view=one&at=0&done=" + id);
        categories.removeSplit(id);
        assertThat(locationOf(postRaw("/transactions/" + id + "/split", parts + "&from=todo"))).as("no position is the first").endsWith("/review?view=one&at=0&done=" + id);
    }

    @Test
    void aRefusedSplitFromToDoShowsTheFormAgainWithTheMarkerAndTheFormOpenedFromToDoCancelsBackToThePage() throws Exception {
        long id = groceryPayment("TD-2");

        HttpResponse<String> refused = postRaw("/transactions/" + id + "/split",
                "category=" + categoryByName("Groceries") + "&amount=60.00&note=&category=" + categoryByName("Shopping") + "&amount=39.99&note=&from=todo&at=3");

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("name=\"from\" value=\"todo\"").contains("name=\"at\" value=\"3\"").contains("Nothing was saved");
        assertThat(categories.split(id)).isEmpty();
        String form = get("/transactions/" + id + "/split?from=todo&at=2").body();
        assertThat(form).contains("name=\"from\" value=\"todo\"").contains("name=\"at\" value=\"2\"")
                .contains("href=\"/transactions/" + id + "?from=todo&amp;at=2\"");
        assertThat(get("/transactions/" + id + "/split?from=todo&at=2&rows=4").body()).contains("name=\"at\" value=\"2\"");
        String plain = get("/transactions/" + id + "/split").body();
        assertThat(plain).doesNotContain("name=\"from\"").doesNotContain("name=\"at\"").contains("href=\"/transactions/" + id + "\"");
        assertThat(get("/transactions/" + id + "/split?from=other&at=2").body()).doesNotContain("name=\"from\"");
    }

    @Test
    void theTransactionPageOpenedFromToDoSaysBackToToDoKeepsTheMarkerInEveryFormAndANoteKeepsItInTheAddress() throws Exception {
        long id = groceryPayment("TD-3");

        String page = get("/transactions/" + id + "?from=todo&at=2").body();

        assertThat(page).contains("Back to To do").contains("href=\"/review?view=one&amp;at=2\"").doesNotContain("All transactions");
        assertThat(page).contains("name=\"from\" value=\"todo\"").contains("name=\"at\" value=\"2\"");
        assertThat(page).as("Split keeps the marker").contains("href=\"/transactions/" + id + "/split?from=todo&amp;at=2\"");
        assertThat(get("/transactions/" + id).body()).contains("All transactions").doesNotContain("Back to To do").doesNotContain("name=\"from\"")
                .contains("href=\"/transactions/" + id + "/split\"");
        assertThat(get("/transactions/" + id + "?from=other&at=2").body()).contains("All transactions").doesNotContain("name=\"from\"");
        assertThat(get("/transactions/" + id + "?from=todo&at=oops").body()).contains("href=\"/review?view=one&amp;at=0\"");

        HttpResponse<String> note = post("/transactions/" + id + "/note", Map.of("note", "hello", "from", "todo", "at", "2"));

        assertThat(locationOf(note)).endsWith("/transactions/" + id + "?from=todo&at=2");
        assertThat(locationOf(post("/transactions/" + id + "/note", Map.of("note", "again")))).endsWith("/transactions/" + id);
    }

    @Test
    void aTransferMarkedFromToDoReturnsToTheNextCardAndARefusalKeepsThePageWithTheMarker() throws Exception {
        long current = accounts.addManual("Todo Current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000095").id();
        transactions.deliver(current, Source.CSV, List.of(booked(LocalDate.of(2026, 8, 4), -1234, "Example Move Shop", "Plain payment", "TD-SHOP"),
                booked(LocalDate.of(2026, 8, 5), -2000, "Example Move Shop", "Other payment", "TD-OTHER"),
                new DeliveredTransaction(LocalDate.of(2026, 8, 6), null, -500, "EUR", "Example Move Shop", null, "Waiting", TransactionStatus.PENDING, "TD-PEND", "raw")));
        long shop = idOf(current, "TD-SHOP");
        long other = idOf(current, "TD-OTHER");
        long pending = idOf(current, "TD-PEND");

        HttpResponse<String> refused = post("/transactions/" + pending + "/transfer", Map.of("from", "todo", "at", "3"));
        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("name=\"from\" value=\"todo\"").contains("name=\"at\" value=\"3\"").contains("Back to To do");

        HttpResponse<String> marked = post("/transactions/" + shop + "/transfer", Map.of("from", "todo", "at", "3"));
        assertThat(marked.statusCode()).isEqualTo(302);
        assertThat(locationOf(marked)).as("a transfer row stays in the inbox, so the card moves on").endsWith("/review?view=one&at=4&done=" + shop);

        assertThat(locationOf(post("/transactions/" + other + "/transfer", Map.of("from", "todo")))).endsWith("/review?view=one&at=1&done=" + other);
        assertThat(locationOf(post("/transactions/" + shop + "/transfer/undo", Map.of("from", "todo", "at", "3"))))
                .as("a correction stays on the page").endsWith("/transactions/" + shop + "?from=todo&at=3");
        assertThat(locationOf(post("/transactions/" + shop + "/transfer", Map.of("from", "other", "at", "3")))).endsWith("/transactions/" + shop);
    }
}
