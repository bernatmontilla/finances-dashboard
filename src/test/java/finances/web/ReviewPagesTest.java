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
import finances.testing.ShownDates;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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

/** The review inbox, the rule offered after a correction and the overview notice, through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReviewPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-review");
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
    private long business;

    /** Every test starts with an empty inbox: the application, and so its database, is shared by the tests of this class. */
    @BeforeEach
    void empty() {
        for (String table : List.of("transfer_rejection", "transfer_choice", "transaction_split_part", "transaction_split", "transaction_category", "transaction_no_category", "transaction_review_skip", "transaction_note", "transactions",
                "category_rule")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        account = accounts.addManual("Review Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        business = accounts.addManual("Review Company", Scope.BUSINESS, Kind.CURRENT, "").id();
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** A form post with the body as written, for a field that is posted more than once (several {@code ids}). */
    private HttpResponse<String> postRaw(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getHtml(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static DeliveredTransaction row(TransactionStatus status, String iban, long cents, String counterparty, String description,
            String reference, LocalDate date) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, iban, description, status, reference, "raw");
    }

    private void deliver(long to, DeliveredTransaction... rows) {
        transactions.deliver(to, Source.CSV, List.of(rows));
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long categoryByName(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private static int listed(String page) {
        Matcher matcher = Pattern.compile("<tr id=\"review-\\d+\"").matcher(page);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    private static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    /** The date as a sentence shows it: {@code 5 January 2027}. */
    private static String longDate(LocalDate date) {
        return date.format(LONG_DATE);
    }

    @Test
    void aLongDescriptionInTheInboxIsCutOffAndOpensToTheWholeTextAShortOneIsLeftAlone() throws Exception {
        String longText = ("Insurance premium for the whole year " + "x".repeat(71)).substring(0, 71);
        String exactly = ("Insurance premium for the whole year " + "x".repeat(70)).substring(0, 70);
        assertThat(longText).hasSize(71);
        deliver(account,
                row(TransactionStatus.BOOKED, "NL10SHOP0000000101", -1000, "Example Insurance", longText, "CLIP-LONG", DAY),
                row(TransactionStatus.BOOKED, "NL80SHOP0000000102", -1000, "Example Gym", exactly, "CLIP-EXACT", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, "NL53SHOP0000000103", -1000, "Example Energy", "", "CLIP-EMPTY", DAY.minusDays(2)));

        String page = get("/review?view=list").body();

        assertThat(page).contains("<details class=\"clip muted\"><summary><span class=\"clip-text\">" + longText + "</span></summary></details>");
        assertThat(page.split(longText, -1).length - 1).isEqualTo(1);
        assertThat(page).contains("<span class=\"muted\">" + exactly + "</span>");
        assertThat(page.split("<details class=\"clip", -1).length - 1).isEqualTo(1);
    }

    @Test
    void anEmptyInboxSaysSoAndTheOverviewShowsNoNotice() throws Exception {
        HttpResponse<String> page = get("/review?view=list");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("To do").contains("Nothing to review").doesNotContain("<tr id=\"review-");
        assertThat(get("/").body()).doesNotContain("to categorise").doesNotContain("id=\"review-inbox\"").doesNotContain("menu-count");
    }

    @Test
    void theInboxLeavesOutRowsBeforeTheStartDateSaysHowManyAreOlderAndLinksToThem() throws Exception {
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        deliver(account,
                row(TransactionStatus.BOOKED, null, -100, "Inbox Ancient", "before", "S1", LocalDate.of(2026, 9, 30)),
                row(TransactionStatus.BOOKED, null, -200, "Inbox Ancient", "before too", "S2", LocalDate.of(2026, 8, 1)),
                row(TransactionStatus.BOOKED, null, -300, "Inbox Recent", "on the day", "S3", LocalDate.of(2026, 10, 1)));

        String page = get("/review?view=list").body();

        assertThat(page).contains("Inbox Recent").doesNotContain("Inbox Ancient").contains("from 1 October 2026 on")
                .contains("2 older rows are not categorised").contains("href=\"/history-cleanup\"")
                .contains("href=\"/categories#inbox-start\"");
        assertThat(get("/").body()).contains("1 transaction to categorise");
        assertThat(get("/review/counterparty/" + idOf("S1")).statusCode()).as("a row before the date is not in the inbox").isEqualTo(404);
        assertThat(get("/review/counterparty/" + idOf("S3")).statusCode()).isEqualTo(200);

        jdbc.sql("update review_inbox_start set start_date = '2026-08-01' where id = 1").update();

        assertThat(get("/review?view=list").body()).contains("Inbox Ancient").doesNotContain("older rows are not categorised").doesNotContain("older row is not categorised");
        assertThat(get("/").body()).contains("3 transactions to categorise");
    }

    @Test
    void theOlderLineSaysOneRowInTheSingular() throws Exception {
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Inbox Ancient", "before", "S1", LocalDate.of(2026, 9, 30)));

        assertThat(get("/review?view=list").body()).contains("1 older row is not categorised").contains("Nothing to review");
    }

    @Test
    void theInboxListsExactlyWhatWaitsNewestFirstAndTheOverviewCountsItAndLinksToIt() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -100, "Inbox Older", "old row", "V1", DAY.minusDays(3)),
                row(TransactionStatus.BOOKED, null, 2500, "Inbox Newer", "new row", "V2", DAY),
                row(TransactionStatus.BOOKED, null, -300, "Inbox ByHand", "x", "V3", DAY),
                row(TransactionStatus.BOOKED, null, -400, "Inbox ByRule", "x", "V4", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Inbox Skipped", "x", "V5", DAY),
                row(TransactionStatus.PENDING, null, -600, "Inbox Pending", "x", null, DAY));
        categories.addRule(new CategoryService.RuleInput("inbox byrule", null, null, null, null, null, categoryByName("Shopping")));
        categories.categoriseNew();
        categories.setHand(idOf("V3"), categoryByName("Groceries"));
        categories.skip(idOf("V5"));

        String page = get("/review?view=list").body();

        assertThat(page).contains("Inbox Older").contains("Inbox Newer").doesNotContain("Inbox ByHand").doesNotContain("Inbox ByRule")
                .doesNotContain("Inbox Skipped").doesNotContain("Inbox Pending");
        assertThat(page.indexOf("Inbox Newer")).isLessThan(page.indexOf("Inbox Older"));
        assertThat(page).contains(ShownDates.shortDate(DAY, accounts.today())).contains("Review Account").contains("€25.00").contains("− €1.00")
                .contains("href=\"/transactions/" + idOf("V1") + "\"").contains("action=\"/review/" + idOf("V1") + "/category\"")
                .contains("action=\"/review/" + idOf("V1") + "/skip\"").contains("Leave uncategorised");
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("Remember this as a rule?");
        String overview = get("/").body();
        assertThat(overview).contains("id=\"review-inbox\"").contains("2 transactions to categorise").contains("href=\"/review\"");
        // Issue #303: the menu of every page shows the same count as the overview, with a text for a screen reader.
        for (String path : new String[] {"/", "/accounts", "/no-such-page"}) {
            assertThat(getHtml(path).body()).as(path).contains("<span class=\"menu-count\"><span>2</span><span class=\"visually-hidden\">2 waiting</span>");
        }

        categories.setHand(idOf("V1"), categoryByName("Groceries"));
        assertThat(get("/").body()).contains("1 transaction to categorise");
        categories.setHand(idOf("V2"), categoryByName("Income"));
        assertThat(get("/").body()).doesNotContain("to categorise");
    }

    @Test
    void aSplitRowIsNotInTheInboxNotCountedByTheOverviewAndNotChangedByApplyingRulesOrRemembering() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -10000, "Inbox Split Shop", "split row", "SPL-1", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Inbox Split Shop", "plain row", "SPL-2", DAY));
        long split = idOf("SPL-1");
        categories.setSplit(split, List.of(new finances.categories.SplitParts.Row(String.valueOf(categoryByName("Groceries")), "60.00", ""),
                new finances.categories.SplitParts.Row(String.valueOf(categoryByName("Shopping")), "", "")));

        String page = get("/review?view=list").body();
        assertThat(page).contains("plain row").doesNotContain("split row");
        assertThat(get("/").body()).contains("1 transaction to categorise");

        categories.addRule(new CategoryService.RuleInput("inbox split shop", null, null, null, null, null, categoryByName("Energy")));
        String partsBefore = jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString();
        HttpResponse<String> preview = get("/rules/apply");
        assertThat(preview.statusCode()).isEqualTo(200);
        categories.apply(categories.preview().fingerprint());
        categories.setHand(idOf("SPL-2"), categoryByName("Groceries"));

        assertThat(categories.assignment(split).how()).isEqualTo(finances.categories.Assignment.How.SPLIT);
        // The hidden rule column under the split is refreshed by Apply (issue #352 changes this assertion: it used to stay empty).
        assertThat(jdbc.sql("select count(*) from transactions where id = ? and rule_category_id = ?").params(split, categoryByName("Energy")).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString()).isEqualTo(partsBefore);
    }

    @Test
    void theInboxPagesAtFiftyRows() throws Exception {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            rows.add(row(TransactionStatus.BOOKED, null, -100 - i, "Paged Shop", "row " + i, "PG" + i, DAY.minusDays(i)));
        }
        deliver(account, rows.toArray(DeliveredTransaction[]::new));

        String first = get("/review?view=list").body();
        String second = get("/review?page=1").body();

        assertThat(listed(first)).isEqualTo(50);
        assertThat(first).contains("href=\"/review?page=1\"").contains("Older transactions").doesNotContain("Newer transactions");
        assertThat(listed(second)).isEqualTo(1);
        assertThat(second).contains("href=\"/review?page=0\"").contains("Newer transactions").doesNotContain("Older transactions");
        assertThat(get("/review?page=2").body()).contains("No transactions on this page.");
        assertThat(get("/review?page=abc").statusCode()).isEqualTo(200);
    }

    @Test
    void settingACategoryFromARowStoresAHandChoiceTakesTheRowOutAndOffersTheRule() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Setter Shop", "one", "SE1", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Setter Shop", "two", "SE2", DAY.minusDays(1)));
        long first = idOf("SE1");

        HttpResponse<String> set = post("/review/" + first + "/category", Map.of("category", String.valueOf(categoryByName("Groceries")), "page", "0"));

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(set.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&offer=" + first + "#offer");
        assertThat(categories.assignment(first).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        String page = get("/review?page=0&offer=" + first).body();
        assertThat(page).contains("Remember this as a rule?").contains("the category Groceries").contains("value=\"Setter Shop\"")
                .contains("It would also catch 1 other transaction in the review inbox").contains("Made from")
                .contains("action=\"/review/" + idOf("SE2") + "/category\"");
        assertThat(page).doesNotContain("action=\"/review/" + first + "/category\"");
        assertThat(get("/review?offer=999999").statusCode()).isEqualTo(200);
        assertThat(get("/review?offer=abc").statusCode()).isEqualTo(200);
    }

    @Test
    void theInboxLinksEachRowWithACounterpartyToItsGroupPageAndAGroupPageOfAnUnknownOrUnnamedOrSetRowIsNotFound() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Group Shop", "one", "GP1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, null, "nameless", "GP2", DAY),
                row(TransactionStatus.BOOKED, null, -1200, "Group Shop", "three", "GP3", DAY.minusDays(1)));
        long named = idOf("GP1");

        String inbox = get("/review?view=list").body();

        assertThat(inbox).contains("href=\"/review/counterparty/" + named + "?page=0\"").contains("Choose several of this counterparty");
        assertThat(inbox.split("Choose several of this counterparty", -1).length - 1).isEqualTo(2);
        // Issue #851: one main action (filled); the other answer to the same question, Leave, is outlined.
        String counterparty = get("/review/counterparty/" + named).body();
        assertThat(counterparty.split("class=\"filled\"", -1).length - 1).as("one filled button").isEqualTo(1);
        assertThat(counterparty).contains("class=\"filled\">Set on the ticked transactions</button>").contains("class=\"outlined\"").doesNotContain("secondary");
        assertThat(get("/review/counterparty/999999").statusCode()).isEqualTo(404);
        assertThat(get("/review/counterparty/" + idOf("GP2")).statusCode()).isEqualTo(404);
        categories.setHand(named, categoryByName("Groceries"));
        assertThat(get("/review/counterparty/" + named).statusCode()).isEqualTo(404);
        assertThat(post("/review/counterparty/" + named + "/category", Map.of("ids", String.valueOf(named), "category", "1")).statusCode()).isEqualTo(404);
    }

    @Test
    void theInboxLinkShowsHowManyRowsTheCounterpartyHasAndIsLeftOutWhenItIsAloneIncludingOtherPagesAndOtherScopes() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1000, "Example Gym", "one", "CN1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "example  gym", "two", "CN2", DAY),
                row(TransactionStatus.BOOKED, null, -1200, "Example Telecom", "three", "CN3", DAY));
        deliver(business, row(TransactionStatus.BOOKED, null, -1300, "Example Gym", "four", "CN4", DAY));

        String inbox = get("/review?view=list").body();

        assertThat(inbox.split("\\(2 in the inbox\\)", -1).length - 1).isEqualTo(2);
        assertThat(inbox).doesNotContain("(3 in the inbox)");
        assertThat(inbox).doesNotContain("href=\"/review/counterparty/" + idOf("CN3") + "?page=0\"").doesNotContain("href=\"/review/counterparty/" + idOf("CN4") + "?page=0\"");
        assertThat(inbox).contains("href=\"/review/counterparty/" + idOf("CN1") + "?page=0\"").contains("<span>(2 in the inbox)</span>");
    }

    @Test
    void theGroupPageListsEveryRowOfTheCounterpartyTickedInsideALabelWithTheCategoriesOfItsScope() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Group Shop", "one", "GP1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "group  shop", "two", "GP2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -1200, "Other Shop", "three", "GP3", DAY));
        deliver(business, row(TransactionStatus.BOOKED, null, -1300, "Group Shop", "business", "GP4", DAY));
        long first = idOf("GP1");

        String page = get("/review/counterparty/" + first).body();

        assertThat(page).contains("Group Shop: 2 transactions without a category").contains("No rule is made");
        assertThat(page).contains("<input type=\"checkbox\" name=\"ids\" value=\"" + first + "\" checked=\"checked\">")
                .contains("<input type=\"checkbox\" name=\"ids\" value=\"" + idOf("GP2") + "\" checked=\"checked\">")
                .doesNotContain("value=\"" + idOf("GP3") + "\"").doesNotContain("value=\"" + idOf("GP4") + "\"");
        assertThat(page.split("<label class=\"tick\">", -1).length - 1).isEqualTo(2);
        assertThat(page).contains("action=\"/review/counterparty/" + first + "/category\"").contains(">Groceries</option>")
                .doesNotContain(">Business costs</option>").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(get("/review/counterparty/" + idOf("GP4")).body()).contains(">Business costs</option>").doesNotContain(">Groceries</option>");
    }

    @Test
    void settingTwoOfThreeTickedRowsRedirectsGivesThemTheCategoryLeavesTheThirdAndTheNoticeSaysHowMany() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Group Shop", "one", "GP1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Group Shop", "two", "GP2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -1200, "Group Shop", "three", "GP3", DAY.minusDays(2)));
        long rules = categories.rules().size();

        HttpResponse<String> set = postRaw("/review/counterparty/" + idOf("GP1") + "/category",
                "ids=" + idOf("GP1") + "&ids=" + idOf("GP3") + "&category=" + categoryByName("Groceries") + "&page=0");

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(set.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&set=2#set");
        assertThat(categories.assignment(idOf("GP1")).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(categories.assignment(idOf("GP3")).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(categories.assignment(idOf("GP2")).has()).isFalse();
        String inbox = get("/review?page=0&set=2").body();
        assertThat(listed(inbox)).isEqualTo(1);
        assertThat(inbox).contains("id=\"set\"").contains("2 transactions were given their category.").doesNotContain("Remember this as a rule?");
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(get("/review?set=abc").statusCode()).isEqualTo(200);
    }

    @Test
    void theGroupPageHasALeaveUncategorisedButtonInTheSameFormAndPostingItMarksTheTickedRowsAndTheNoticeSaysHowMany() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Leave Shop", "one", "LV1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Leave Shop", "two", "LV2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -1200, "Leave Shop", "three", "LV3", DAY.minusDays(2)));
        long first = idOf("LV1");
        String group = get("/review/counterparty/" + first).body();
        assertThat(group).contains("formaction=\"/review/counterparty/" + first + "/skip\"").contains("Leave the ticked uncategorised")
                .contains("formnovalidate").contains("or leave them uncategorised");

        HttpResponse<String> left = postRaw("/review/counterparty/" + first + "/skip", "ids=" + first + "&ids=" + idOf("LV3") + "&category=&page=0");

        assertThat(left.statusCode()).isEqualTo(302);
        assertThat(left.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&left=2#left");
        assertThat(categories.skipped(first)).isTrue();
        assertThat(categories.skipped(idOf("LV3"))).isTrue();
        assertThat(categories.skipped(idOf("LV2"))).isFalse();
        assertThat(categories.assignment(first).has()).isFalse();
        String inbox = get("/review?page=0&left=2").body();
        assertThat(listed(inbox)).isEqualTo(1);
        assertThat(inbox).contains("id=\"left\"").contains("2 transactions were left uncategorised.").doesNotContain("Remember this as a rule?");
        assertThat(get("/review?left=1").body()).contains("1 transaction was left uncategorised.");
        assertThat(get("/review?left=0").body()).contains("No transaction was left out");
        assertThat(get("/review?left=abc").statusCode()).isEqualTo(200);
        assertThat(get("/").body()).contains("1 transaction to categorise");
    }

    @Test
    void aRefusedLeavePostShowsTheErrorKeepsTheTicksAsPostedAndStoresNothingAndAnUnknownGroupIsNotFound() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Leave Shop", "one", "LV1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Leave Shop", "two", "LV2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -1200, "Other Shop", "three", "LV3", DAY));
        long first = idOf("LV1");
        String path = "/review/counterparty/" + first + "/skip";

        HttpResponse<String> noRows = post(path, Map.of());
        HttpResponse<String> foreign = postRaw(path, "ids=" + first + "&ids=" + idOf("LV3"));

        assertThat(noRows.statusCode()).isEqualTo(200);
        assertThat(noRows.body()).contains("No transaction is ticked");
        assertThat(foreign.body()).contains("does not belong to this counterparty").contains("value=\"" + first + "\" checked=\"checked\"");
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isZero();
        assertThat(post("/review/counterparty/999999/skip", Map.of("ids", "1")).statusCode()).isEqualTo(404);
    }

    @Test
    void theSeveralPageListsTheRowsOfTheInboxPageOfAnyCounterpartyUntickedWithOneGroupOfCategoriesPerScopeAndLeavesTransfersOut() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1000, "Mixed Shop", "one", "MX1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Mixed Gym", "two", "MX2", DAY),
                row(TransactionStatus.BOOKED, null, -1200, null, "no name", "MX3", DAY),
                row(TransactionStatus.BOOKED, null, -1300, "Mixed Transfer", "move", "MX4", DAY));
        deliver(business, row(TransactionStatus.BOOKED, null, -1400, "Mixed Client", "five", "MX5", DAY));
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'MX4'").update();
        assertThat(get("/review?view=list").body()).contains("href=\"/review/several?page=0\"").contains("Choose several on this page");

        String page = get("/review/several?page=0").body();

        assertThat(page).contains("Several transactions of the review inbox").contains("No rule is made");
        assertThat(page.split("class=\"filled\"", -1).length - 1).as("issue #851: one main action").isEqualTo(1);
        for (String reference : List.of("MX1", "MX2", "MX3", "MX5")) {
            assertThat(page).contains("<input type=\"checkbox\" name=\"ids\" value=\"" + idOf(reference) + "\">");
        }
        assertThat(page).doesNotContain("name=\"ids\" value=\"" + idOf("MX4") + "\"").doesNotContain("checked=\"checked\"").contains("Mixed Shop").contains("Mixed Client")
                .contains("(no counterparty)").contains("action=\"/review/several\"");
        assertThat(page).containsSubsequence("<optgroup label=\"Private\">", ">Groceries</option>", "<optgroup label=\"Business\">", ">Business costs</option>");
        assertThat(page.indexOf("Business costs")).isGreaterThan(page.indexOf("label=\"Business\""));
        PageAssertions.assertScriptOnlyFromTheApp(page);
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
        assertThat(getHtml("/review/several?page=7").statusCode()).isEqualTo(302);
    }

    @Test
    void theSeveralPageGoesBackToTheInboxWhenNoRowCanBeTicked() throws Exception {
        HttpResponse<String> empty = get("/review/several?page=0");

        assertThat(empty.statusCode()).isEqualTo(302);
        assertThat(empty.headers().firstValue("Location").orElse("")).endsWith("/review?page=0");
        assertThat(get("/review?view=list").body()).doesNotContain("Choose several on this page");
    }

    @Test
    void postingTheSeveralPageSetsTheCategoryOnTheTickedRowsOfDifferentCounterpartiesRedirectsMakesNoRuleAndOffersNone() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1000, "Mixed Shop", "one", "MX1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Mixed Gym", "two", "MX2", DAY),
                row(TransactionStatus.BOOKED, null, -1200, "Mixed Left", "three", "MX3", DAY));
        long rules = categories.rules().size();

        HttpResponse<String> set = postRaw("/review/several", "ids=" + idOf("MX1") + "&ids=" + idOf("MX2") + "&category=" + categoryByName("Groceries") + "&page=0");

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(set.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&set=2#set");
        assertThat(categories.assignment(idOf("MX1")).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(categories.assignment(idOf("MX2")).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(categories.assignment(idOf("MX3")).has()).isFalse();
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(get("/review?page=0&set=2").body()).contains("2 transactions were given their category.").doesNotContain("Remember this as a rule?");
    }

    @Test
    void aRefusedSeveralPostShowsTheErrorKeepsTheTicksAndTheCategoryAsPostedAndStoresNothing() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1000, "Mixed Shop", "one", "MX1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Mixed Gym", "two", "MX2", DAY));
        deliver(business, row(TransactionStatus.BOOKED, null, -1400, "Mixed Client", "five", "MX5", DAY));
        long groceries = categoryByName("Groceries");

        HttpResponse<String> wrongScope = postRaw("/review/several", "ids=" + idOf("MX1") + "&ids=" + idOf("MX5") + "&category=" + groceries);
        HttpResponse<String> noCategory = post("/review/several", Map.of("ids", String.valueOf(idOf("MX1")), "category", ""));
        HttpResponse<String> noRows = post("/review/several", Map.of("category", String.valueOf(groceries)));
        HttpResponse<String> gone = postRaw("/review/several", "ids=" + idOf("MX1") + "&ids=999999&category=" + groceries);

        assertThat(wrongScope.statusCode()).isEqualTo(200);
        assertThat(wrongScope.body()).contains("value=\"" + idOf("MX1") + "\" checked=\"checked\"").contains("value=\"" + idOf("MX5") + "\" checked=\"checked\"")
                .doesNotContain("value=\"" + idOf("MX2") + "\" checked=\"checked\"").contains("<option value=\"" + groceries + "\" selected=\"selected\">");
        assertThat(noCategory.body()).contains("choose a category").contains("value=\"" + idOf("MX1") + "\" checked=\"checked\"");
        assertThat(noRows.body()).contains("No transaction is ticked");
        assertThat(gone.statusCode()).isEqualTo(200);
        assertThat(gone.body()).contains("check the list and confirm again");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void aRefusedGroupPostShowsTheErrorKeepsTheTicksAsPostedAndStoresNothing() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1000, "Group Shop", "one", "GP1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Group Shop", "two", "GP2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -1200, "Other Shop", "three", "GP3", DAY));
        long first = idOf("GP1");
        String path = "/review/counterparty/" + first + "/category";

        HttpResponse<String> noCategory = post(path, Map.of("ids", String.valueOf(first), "category", ""));
        HttpResponse<String> noRows = post(path, Map.of("category", String.valueOf(categoryByName("Groceries"))));
        HttpResponse<String> foreign = postRaw(path, "ids=" + first + "&ids=" + idOf("GP3") + "&category=" + categoryByName("Groceries"));

        assertThat(noCategory.statusCode()).isEqualTo(200);
        assertThat(noCategory.body()).contains("choose a category").contains("value=\"" + first + "\" checked=\"checked\"")
                .doesNotContain("value=\"" + idOf("GP2") + "\" checked=\"checked\"");
        assertThat(noRows.body()).contains("No transaction is ticked");
        assertThat(foreign.body()).contains("does not belong to this counterparty").contains("<option value=\"" + categoryByName("Groceries") + "\" selected=\"selected\">");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void aCategoryThatIsArchivedOfTheOtherScopeOrNotChosenShowsTheErrorOnTheInboxAndStoresNothing() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Refused Shop", "one", "RF1", DAY));
        long id = idOf("RF1");
        long archived = categories.add("Review archived", null).id();
        categories.archive(archived);

        HttpResponse<String> archivedResponse = post("/review/" + id + "/category", Map.of("category", String.valueOf(archived)));
        HttpResponse<String> otherScope = post("/review/" + id + "/category", Map.of("category", String.valueOf(categoryByName("Business costs"))));
        HttpResponse<String> nothing = post("/review/" + id + "/category", Map.of("category", ""));

        assertThat(archivedResponse.statusCode()).isEqualTo(200);
        assertThat(archivedResponse.body()).contains("This category is archived").contains("Refused Shop");
        assertThat(otherScope.body()).contains("does not fit here");
        assertThat(nothing.body()).contains("choose a category");
        assertThat(categories.assignment(id).has()).isFalse();
        assertThat(post("/review/999999/category", Map.of("category", "1")).statusCode()).isEqualTo(404);
    }

    @Test
    void countingAgainShowsTheNewCountAndTheOtherCounterpartiesAndStoresNothing() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Counted Shop", "source", "CN0", DAY),
                row(TransactionStatus.BOOKED, null, -100, "Counted Shop Two", "next", "CN1", DAY),
                row(TransactionStatus.BOOKED, null, -100, "Counted Bakery", "next", "CN2", DAY),
                row(TransactionStatus.BOOKED, null, -100, "Another Place", "next", "CN3", DAY));
        long source = idOf("CN0");
        categories.setHand(source, categoryByName("Groceries"));
        long rules = categories.rules().size();
        Map<String, String> form = Map.of("source", String.valueOf(source), "counterparty", "Counted", "iban", "", "direction", "out",
                "category", String.valueOf(categoryByName("Groceries")), "action", "check", "page", "0");

        HttpResponse<String> counted = post("/review/rule", form);

        assertThat(counted.statusCode()).isEqualTo(200);
        assertThat(counted.body()).contains("It would also catch 2 other transactions in the review inbox").contains("Other counterparties it would catch:")
                .contains("<span class=\"chip\">Counted Shop Two</span>").contains("<span class=\"chip\">Counted Bakery</span>")
                .doesNotContain("<span class=\"chip\">Another Place</span>");
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(categories.assignment(idOf("CN1")).has()).isFalse();
        assertThat(counted.body()).contains("value=\"Counted\"");
    }

    @Test
    void rememberingARuleSavesItGivesTheMatchingRowsTheirCategoryAndSaysHowManyWereCaught() throws Exception {
        deliver(account,
                row(TransactionStatus.BOOKED, ENERGY_IBAN, -8000, "Remember Energy", "source", "RM0", DAY),
                row(TransactionStatus.BOOKED, ENERGY_IBAN, -8100, "Remember Energy", "two", "RM1", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, ENERGY_IBAN, -8200, "Remember Energy", "three", "RM2", DAY.minusDays(2)),
                row(TransactionStatus.BOOKED, null, -300, "Remember Other", "other", "RM3", DAY));
        long source = idOf("RM0");
        categories.setHand(source, categoryByName("Energy"));
        Map<String, String> form = Map.of("source", String.valueOf(source), "counterparty", "", "iban", ENERGY_IBAN, "direction", "out",
                "category", String.valueOf(categoryByName("Energy")), "page", "0");

        HttpResponse<String> saved = post("/review/rule", form);

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&caught=2#caught");
        assertThat(categories.rules()).hasSize(1);
        assertThat(categories.assignment(idOf("RM1")).categoryName()).isEqualTo("Energy");
        assertThat(categories.assignment(idOf("RM2")).how()).isEqualTo(finances.categories.Assignment.How.RULE);
        assertThat(categories.assignment(source).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        String page = get("/review?page=0&caught=2").body();
        assertThat(page).contains("The rule was saved and gave 2 other transactions their category.").contains("Remember Other")
                .doesNotContain("action=\"/review/" + idOf("RM1") + "/category\"");
        assertThat(get("/review?caught=0").body()).contains("It caught no other transaction");
        assertThat(get("/review?caught=1").body()).contains("gave 1 other transaction its category");
    }

    @Test
    void aRuleThatIsBlankTooGeneralOrNotMatchingTheSourceIsRefusedOnTheInboxAndStoresNothing() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Refusal Shop", "source", "RU0", DAY),
                row(TransactionStatus.BOOKED, null, -100, "PIN BETALING 12", "pin", "RU1", DAY));
        long source = idOf("RU0");
        categories.setHand(source, categoryByName("Groceries"));
        String category = String.valueOf(categoryByName("Groceries"));

        HttpResponse<String> blank = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "", "iban", "", "direction", "",
                "category", category));
        HttpResponse<String> broad = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "Pin", "iban", "", "direction", "",
                "category", category));
        HttpResponse<String> unrelated = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "Somewhere Else", "iban", "",
                "direction", "", "category", category));
        HttpResponse<String> badIban = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "", "iban", "NOT AN IBAN",
                "direction", "", "category", category));

        assertThat(blank.body()).contains("Fill in at least one");
        assertThat(broad.body()).contains("too general");
        assertThat(unrelated.body()).contains("would not match the transaction it was made from");
        assertThat(badIban.body()).contains("not an IBAN");
        for (HttpResponse<String> refused : List.of(blank, broad, unrelated, badIban)) {
            assertThat(refused.statusCode()).isEqualTo(200);
            assertThat(refused.body()).contains("Remember this as a rule?").contains("Nothing was saved");
        }
        assertThat(categories.rules()).isEmpty();
        assertThat(categories.assignment(idOf("RU1")).has()).isFalse();
        assertThat(post("/review/rule", Map.of("source", "999999", "counterparty", "x", "iban", "", "direction", "", "category", category)).statusCode())
                .isEqualTo(404);
    }

    @Test
    void aRefusedRuleOfferNamesTheFieldItBelongsToAndAWholeFormRefusalNamesNone() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Field Shop", "source", "RF0", DAY));
        long source = idOf("RF0");
        categories.setHand(source, categoryByName("Groceries"));
        String category = String.valueOf(categoryByName("Groceries"));

        HttpResponse<String> badIban = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "", "iban", "NOT AN IBAN",
                "direction", "", "category", category));
        HttpResponse<String> blank = post("/review/rule", Map.of("source", String.valueOf(source), "counterparty", "", "iban", "", "direction", "",
                "category", category));

        FieldErrorsPagesTest.assertNamesField(badIban, "offer-iban");
        assertThat(blank.body()).contains("Fill in at least one").doesNotContain("class=\"error-link\"").doesNotContain("aria-invalid=\"true\"");
    }

    @Test
    void everyInboxRowOffersNoCategoryAndChoosingItMarksTheRowTakesItOutAndOffersNoRule() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Nothing Shop", "one", "NC1", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Nothing Shop", "two", "NC2", DAY.minusDays(1)));
        long first = idOf("NC1");

        String page = get("/review?view=list").body();
        assertThat(page).contains("<option value=\"none\">No category (rules leave it alone)</option>");
        assertThat(Pattern.compile("value=\"none\"").matcher(page).results().count()).isEqualTo(2);

        HttpResponse<String> set = post("/review/" + first + "/category", Map.of("category", "none", "page", "0"));

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(set.headers().firstValue("Location").orElse("")).endsWith("/review?page=0");
        assertThat(categories.assignment(first).how()).isEqualTo(finances.categories.Assignment.How.NONE_BY_HAND);
        assertThat(get("/review?view=list").body()).doesNotContain("id=\"review-" + first + "\"").contains("id=\"review-" + idOf("NC2") + "\"");
        assertThat(get("/").body()).contains("1 transaction to categorise");
        assertThat(post("/review/999999/category", Map.of("category", "none")).statusCode()).isEqualTo(404);
    }

    @Test
    void theInboxHelpListsWhichDigitMeansWhichCategoryForEachScopeOnThePageAndEachRowCarriesItsDigits() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1000, "Digit Shop", "one", "DG1", DAY),
                row(TransactionStatus.BOOKED, null, -1100, "Digit Done", "two", "DG2", DAY),
                row(TransactionStatus.BOOKED, null, -1200, "Digit Done", "three", "DG3", DAY),
                row(TransactionStatus.BOOKED, null, -1300, "Digit Done", "four", "DG4", DAY));
        deliver(business, row(TransactionStatus.BOOKED, null, -1400, "Digit Company", "five", "DG5", DAY));
        long energy = categoryByName("Energy");
        long groceries = categoryByName("Groceries");
        categories.setHand(idOf("DG2"), energy);
        categories.setHand(idOf("DG3"), energy);
        categories.setHand(idOf("DG4"), groceries);

        String page = get("/review?view=list").body();

        assertThat(page).contains("About the keyboard shortcuts of the review inbox").contains("press Enter to accept its suggestion")
                .contains("s to leave it uncategorised");
        String help = page.substring(page.indexOf("class=\"help\""), page.indexOf("</details>", page.indexOf("class=\"help\"")));
        assertThat(help).contains("<strong>Private</strong>").contains("<strong>Business</strong>");
        String privateList = help.substring(help.indexOf("<strong>Private</strong>"), help.indexOf("<strong>Business</strong>"));
        assertThat(privateList).containsSubsequence("<kbd>1</kbd>", "Energy", "<kbd>2</kbd>", "Groceries", "<kbd>3</kbd>");
        assertThat(privateList).doesNotContain("<kbd>10</kbd>");
        assertThat(Pattern.compile("<kbd>").matcher(privateList).results().count()).isEqualTo(9);
        assertThat(page).contains("id=\"review-" + idOf("DG1") + "\"").contains("tabindex=\"0\"")
                .contains("data-digits=\"" + energy + "," + groceries + ",");
        // A business row's digits are the categories that fit the business scope: the private-only ones are not among them.
        Matcher business = Pattern.compile("id=\"review-" + idOf("DG5") + "\"[^>]*data-digits=\"([^\"]*)\"").matcher(page);
        assertThat(business.find()).isTrue();
        List<String> ids = List.of(business.group(1).split(","));
        assertThat(ids).hasSizeLessThanOrEqualTo(9).doesNotHaveDuplicates();
        for (String id : ids) {
            assertThat(categories.category(Long.parseLong(id)).appliesTo(Scope.BUSINESS)).isTrue();
        }
        PageAssertions.assertScriptOnlyFromTheApp(page);
    }

    @Test
    void theInboxHelpOnlyListsTheScopesOfTheRowsOnThePageAndAnEmptyInboxHasNoHelp() throws Exception {
        assertThat(get("/review?view=list").body()).doesNotContain("keyboard shortcuts");
        deliver(business, row(TransactionStatus.BOOKED, null, -1400, "Digit Company", "five", "DG5", DAY));

        String page = get("/review?view=list").body();

        assertThat(page).contains("<strong>Business</strong>").doesNotContain("<strong>Private</strong>");
    }

    @Test
    void leavingARowUncategorisedTakesItOutOfTheInboxAndTheCountAndPendingOrCategorisedRowsAreRefused() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Skipper Shop", "skip me", "SK1", DAY),
                row(TransactionStatus.BOOKED, null, -100, "Skipper Other", "keep", "SK2", DAY),
                row(TransactionStatus.BOOKED, null, -200, "Skipper Hand", "hand", "SK3", DAY),
                row(TransactionStatus.PENDING, null, -300, "Skipper Pending", "pending", null, DAY));
        categories.setHand(idOf("SK3"), categoryByName("Groceries"));
        long id = idOf("SK1");

        HttpResponse<String> skipped = post("/review/" + id + "/skip", Map.of("page", "0"));

        assertThat(skipped.statusCode()).isEqualTo(302);
        assertThat(skipped.headers().firstValue("Location").orElse("")).endsWith("/review?page=0");
        assertThat(get("/review?view=list").body()).doesNotContain("Skipper Shop").contains("Skipper Other");
        assertThat(get("/").body()).contains("1 transaction to categorise");
        assertThat(get("/transactions/" + id).body()).contains("Left out of the review inbox");
        assertThat(categories.assignment(id).has()).isFalse();
        assertThat(post("/review/" + idOf("SK3") + "/skip", Map.of()).statusCode()).isEqualTo(400);
        long pending = jdbc.sql("select id from transactions where description = 'pending'").query(Long.class).single();
        assertThat(post("/review/" + pending + "/skip", Map.of()).statusCode()).isEqualTo(400);
        assertThat(post("/review/999999/skip", Map.of()).statusCode()).isEqualTo(404);

        post("/transactions/" + id + "/skip/remove", Map.of());
        assertThat(get("/review?view=list").body()).contains("Skipper Shop");
        post("/review/" + id + "/skip", Map.of());
        post("/transactions/" + id + "/category", Map.of("category", String.valueOf(categoryByName("Groceries"))));
        assertThat(categories.skipped(id)).isFalse();
    }

    @Test
    void theInboxIsReachedFromTheCategoriesPageAndFromTheNoCategoryFilter() throws Exception {
        assertThat(get("/categories").body()).contains("href=\"/review\"").contains("Review the transactions without a category");
        assertThat(get("/transactions?category=none").body()).contains("class=\"review-link\"").contains("href=\"/review\"");
        assertThat(get("/transactions").body()).doesNotContain("class=\"review-link\"");
        assertThat(get("/review?view=list").body()).doesNotContain("aria-label=\"Category for this transaction\"");
        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Labelled Shop", "x", "LB1", DAY));
        assertThat(get("/review?view=list").body()).contains("aria-label=\"Category for this transaction\"");
    }

    @Test
    void aCorrectionOfARowWithNeitherCounterpartyNorIbanOffersNoRule() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -100, null, "nameless", "NL1", DAY));
        long id = idOf("NL1");

        HttpResponse<String> set = post("/review/" + id + "/category", Map.of("category", String.valueOf(categoryByName("Groceries"))));

        assertThat(set.statusCode()).isEqualTo(302);
        assertThat(get("/review?offer=" + id).body()).doesNotContain("Remember this as a rule?");
        assertThat(get("/transactions/" + id + "?offer=1").body()).doesNotContain("Remember this as a rule?");
    }

    // ----- category suggestions (issue #310)

    /** The {@code <li>} of one inbox row on a page of the inbox. */
    private static String li(String page, long id) {
        int from = page.indexOf("<tr id=\"review-" + id + "\"");
        assertThat(from).as("row " + id + " is on the page").isNotNegative();
        return page.substring(from, page.indexOf("</tr>", from));
    }

    private long history(String counterparty, String reference, LocalDate date, String category) {
        deliver(account, row(TransactionStatus.BOOKED, null, -900, counterparty, "earlier", reference, date));
        long id = idOf(reference);
        categories.setHand(id, categoryByName(category));
        return id;
    }

    @Test
    void aRowWithHistoryShowsTheSuggestionAsAButtonWithItsNameAndColourDotAndRowsWithoutOneShowNone() throws Exception {
        history("Corner Grocery", "SG-H1", DAY.minusDays(40), "Groceries");
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "SG-A", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Example Landlord", "no history", "SG-B", DAY),
                row(TransactionStatus.BOOKED, null, -700, "Corner Grocery", "own transfer", "SG-C", DAY.minusDays(1)));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(idOf("SG-C")).update();
        long groceries = categoryByName("Groceries");

        String page = get("/review?view=list").body();

        String suggested = li(page, idOf("SG-A"));
        assertThat(suggested).contains("class=\"suggest\"").contains("action=\"/review/" + idOf("SG-A") + "/category\"")
                .contains("name=\"category\" value=\"" + groceries + "\"").contains("aria-label=\"Accept suggestion: Groceries\"")
                .contains("suggestion secondary " + finances.categories.CategoryColour.cssClass(groceries)).contains("<span class=\"dot\" aria-hidden=\"true\">")
                .contains("<span>Groceries</span>").doesNotContain("(also:");
        assertThat(li(page, idOf("SG-B"))).doesNotContain("class=\"suggest\"");
        assertThat(li(page, idOf("SG-C"))).as("a transfer row stays in the inbox as before, with no suggestion").doesNotContain("class=\"suggest\"");
        assertThat(page).contains("Accept all suggestions on this page").contains("href=\"/review/accept-all?page=0\"");
    }

    @Test
    void alsoShowsOnlyWhenTheRowBeforeHadAnotherCategory() throws Exception {
        history("Corner Grocery", "AL-H1", DAY.minusDays(40), "Groceries");
        history("Corner Grocery", "AL-H2", DAY.minusDays(30), "Eating out");
        history("Example Gym", "AL-G1", DAY.minusDays(40), "Shopping");
        history("Example Gym", "AL-G2", DAY.minusDays(30), "Shopping");
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "AL-A", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Example Gym", "monthly", "AL-B", DAY.minusDays(1)));

        String page = get("/review?view=list").body();

        assertThat(li(page, idOf("AL-A"))).contains("<span>Eating out</span>").contains("(also: Groceries)");
        assertThat(li(page, idOf("AL-B"))).contains("<span>Shopping</span>").doesNotContain("(also:");
    }

    @Test
    void theRuleOfferedFromABookkeepingRowWithAHintShowsTheHintAndSavesItAndEmptyingItDropsIt() throws Exception {
        long tool = accounts.ensureBookkeepingAccount().id();
        transactions.deliverFromBookkeeping(tool, List.of(
                new DeliveredTransaction(DAY, null, -1234, "EUR", "Hint Shop", null, "one", TransactionStatus.BOOKED, "HB1",
                        "{\"reference\":\"HB1\",\"category_hint\":\"Fresh Food\"}"),
                new DeliveredTransaction(DAY, null, -500, "EUR", "Hint Shop", null, "two", TransactionStatus.BOOKED, "HB2",
                        "{\"reference\":\"HB2\",\"category_hint\":\"pet food\"}")),
                DAY.withDayOfMonth(1), finances.accounts.Removal.GUARDED);
        long first = idOf("HB1");
        long groceries = categoryByName("Groceries");
        categories.setHand(first, groceries);

        String page = get("/review?page=0&offer=" + first).body();

        assertThat(page).contains("Remember this as a rule?").contains("id=\"offer-hint\"").contains("value=\"Fresh Food\"")
                .contains("It would not catch any other transaction");
        HttpResponse<String> saved = post("/review/rule", Map.of("source", String.valueOf(first), "counterparty", "Hint Shop", "iban", "", "direction", "out",
                "category", String.valueOf(groceries), "hint", "Fresh Food", "action", "save", "page", "0"));
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(categories.rules()).singleElement().satisfies(r -> assertThat(r.categoryHint()).isEqualTo("fresh food"));
        jdbc.sql("delete from category_rule").update();
        HttpResponse<String> without = post("/review/rule", Map.of("source", String.valueOf(first), "counterparty", "Hint Shop", "iban", "", "direction", "out",
                "category", String.valueOf(groceries), "hint", "", "action", "save", "page", "0"));
        assertThat(without.statusCode()).isEqualTo(302);
        assertThat(categories.rules()).singleElement().satisfies(r -> assertThat(r.categoryHint()).isNull());
    }

    @Test
    void theRuleOfferedFromARowWithoutAHintHasNoHintField() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Setter Shop", "one", "NH1", DAY));
        long id = idOf("NH1");
        categories.setHand(id, categoryByName("Groceries"));

        assertThat(get("/review?page=0&offer=" + id).body()).contains("Remember this as a rule?").doesNotContain("offer-hint");
    }

    @Test
    void postingTheSuggestionButtonStoresTheHandChoiceAndRedirectsToTheRuleOfferLikeTheSelectDoes() throws Exception {
        history("Corner Grocery", "PB-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "PB-A", DAY));
        long id = idOf("PB-A");

        HttpResponse<String> accepted = post("/review/" + id + "/category", Map.of("category", String.valueOf(categoryByName("Groceries")), "page", "0"));

        assertThat(accepted.statusCode()).isEqualTo(302);
        assertThat(accepted.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&offer=" + id + "#offer");
        assertThat(categories.assignment(id).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(get("/review?page=0&offer=" + id).body()).contains("Remember this as a rule?");
    }

    @Test
    void theAcceptAllPageListsExactlyTheRowsThatHaveASuggestionAndChangesNothing() throws Exception {
        history("Corner Grocery", "AA-H1", DAY.minusDays(40), "Groceries");
        history("Example Energy", "AA-H2", DAY.minusDays(40), "Energy");
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "AA-A", DAY),
                row(TransactionStatus.BOOKED, null, -8000, "Example Energy", "bill", "AA-B", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Example Landlord", "no history", "AA-C", DAY));
        long hand = jdbc.sql("select count(*) from transaction_category").query(Long.class).single();

        HttpResponse<String> page = get("/review/accept-all?page=0");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Accept all suggestions on this page").contains("Accept all 2 suggestions")
                .contains("name=\"pick\" value=\"" + idOf("AA-A") + ":" + categoryByName("Groceries") + "\"")
                .contains("name=\"pick\" value=\"" + idOf("AA-B") + ":" + categoryByName("Energy") + "\"")
                .doesNotContain("review-" + idOf("AA-C") + "\"").contains("href=\"/review?page=0\"");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(hand);
        assertThat(get("/review?page=0").body()).contains("Corner Grocery").contains("Example Landlord");
    }

    @Test
    void acceptingAllStoresHandChoicesSaysHowManyMakesNoRuleAndOffersNone() throws Exception {
        history("Corner Grocery", "PA-H1", DAY.minusDays(40), "Groceries");
        history("Example Energy", "PA-H2", DAY.minusDays(40), "Energy");
        deliver(account,
                row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "PA-A", DAY),
                row(TransactionStatus.BOOKED, null, -8000, "Example Energy", "bill", "PA-B", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Example Landlord", "no history", "PA-C", DAY));
        long rules = categories.rules().size();

        HttpResponse<String> accepted = postRaw("/review/accept-all", "page=0&pick=" + idOf("PA-A") + ":" + categoryByName("Groceries")
                + "&pick=" + idOf("PA-B") + ":" + categoryByName("Energy"));

        assertThat(accepted.statusCode()).isEqualTo(302);
        assertThat(accepted.headers().firstValue("Location").orElse("")).endsWith("/review?page=0&set=2#set");
        assertThat(categories.assignment(idOf("PA-A")).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(categories.assignment(idOf("PA-B")).categoryName()).isEqualTo("Energy");
        assertThat(categories.assignment(idOf("PA-C")).has()).isFalse();
        assertThat(categories.rules()).hasSize((int) rules);
        String inbox = get("/review?page=0&set=2").body();
        assertThat(listed(inbox)).isEqualTo(1);
        assertThat(inbox).contains("2 transactions were given their category.").doesNotContain("Remember this as a rule?")
                .doesNotContain("Accept all suggestions on this page");
    }

    @Test
    void aRefusedAcceptAllShowsTheConfirmPageAgainWithTheErrorAndStoresNothing() throws Exception {
        history("Corner Grocery", "RF-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "RF-A", DAY));
        long hand = jdbc.sql("select count(*) from transaction_category").query(Long.class).single();

        HttpResponse<String> malformed = postRaw("/review/accept-all", "page=0&pick=abc");
        HttpResponse<String> nothing = postRaw("/review/accept-all", "page=0");
        HttpResponse<String> business = postRaw("/review/accept-all", "page=0&pick=" + idOf("RF-A") + ":" + categoryByName("Business costs"));
        HttpResponse<String> unknown = postRaw("/review/accept-all", "page=0&pick=999999:" + categoryByName("Groceries"));

        assertThat(malformed.statusCode()).isEqualTo(200);
        assertThat(malformed.body()).contains("choose a category").contains("Accept all suggestions on this page");
        assertThat(nothing.body()).contains("No transaction is ticked");
        assertThat(business.body()).contains("does not fit here");
        assertThat(unknown.statusCode()).isEqualTo(200);
        assertThat(unknown.body()).contains("no longer exists").contains("Accept all suggestions on this page").contains("Corner Grocery");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(hand);
    }

    @Test
    void aRowDeletedAfterTheConfirmPageWasShownGivesTheConfirmPageAgainWithoutItAndStoresNothing() throws Exception {
        history("Corner Grocery", "RF-H2", DAY.minusDays(40), "Groceries");
        history("Example Energy", "RF-H3", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "RF-B", DAY),
                row(TransactionStatus.BOOKED, null, -2345, "Example Energy", "monthly", "RF-C", DAY));
        long hand = jdbc.sql("select count(*) from transaction_category").query(Long.class).single();
        String groceries = String.valueOf(categoryByName("Groceries"));
        String body = "page=0&pick=" + idOf("RF-B") + ":" + groceries + "&pick=" + idOf("RF-C") + ":" + groceries;
        assertThat(get("/review/accept-all?page=0").body()).contains("Corner Grocery").contains("Example Energy");
        jdbc.sql("delete from transaction_category where transaction_id = ?").param(idOf("RF-C")).update();
        jdbc.sql("delete from transactions where reference = 'RF-C'").update();

        HttpResponse<String> again = postRaw("/review/accept-all", body);

        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(again.body()).contains("no longer exists").contains("Nothing was saved").contains("Corner Grocery").doesNotContain("Example Energy");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(hand);
    }

    @Test
    void whenTheOnlyRowWithASuggestionIsGoneTheConfirmGoesBackToTheInboxAndStoresNothing() throws Exception {
        history("Corner Grocery", "RF-H4", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "RF-D", DAY));
        long hand = jdbc.sql("select count(*) from transaction_category").query(Long.class).single();
        String body = "page=0&pick=" + idOf("RF-D") + ":" + categoryByName("Groceries");
        jdbc.sql("delete from transactions where reference = 'RF-D'").update();

        HttpResponse<String> gone = postRaw("/review/accept-all", body);

        assertThat(gone.statusCode()).isEqualTo(302);
        assertThat(gone.headers().firstValue("Location").orElse("")).endsWith("/review?page=0");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(hand);
    }

    @Test
    void aNewShopShowsWhatItLooksLikeOnTheCardTheListAndTheConfirmPageAndNothingIsStored() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "first time", "NW-A", DAY));
        String groceries = "name=\"category\" value=\"" + categoryByName("Groceries") + "\"";

        assertThat(get("/review?view=one&at=0").body()).contains("This looks like a supermarket.").contains("Yes, Groceries").contains(groceries)
                .doesNotContain("You usually file this under");
        assertThat(li(get("/review?view=list").body(), idOf("NW-A"))).contains("This looks like a supermarket.").contains(groceries);
        assertThat(get("/review/accept-all?page=0").body()).contains("This looks like a supermarket.");
        assertThat(categories.assignment(idOf("NW-A")).has()).isFalse();

        jdbc.sql("update transactions set source = 'bank', raw = '{\"merchant_category_code\":\"5812\"}' where id = ?").param(idOf("NW-A")).update();
        assertThat(get("/review?view=one&at=0").body()).contains("The bank says this is a restaurant or café.").contains("Yes, Eating out");
    }

    @Test
    void theAcceptAllLinkIsHiddenAndThePageGoesBackWhenNoRowHasASuggestion() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -500, "Example Landlord", "no history", "NS-A", DAY));

        assertThat(get("/review?view=list").body()).doesNotContain("Accept all suggestions").doesNotContain("class=\"suggest\"");
        HttpResponse<String> none = get("/review/accept-all?page=0");
        assertThat(none.statusCode()).isEqualTo(302);
        assertThat(none.headers().firstValue("Location").orElse("")).endsWith("/review?page=0");
    }

    // ----- To do: the card, its answers, the view that is remembered and the tabs (issue #725)

    private HttpResponse<String> getWithCookie(String path, String cookie) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    private static String tabsOf(String page) {
        int from = page.indexOf("class=\"tabs\"");
        assertThat(from).as("the tabs of To do are on the page").isNotNegative();
        return page.substring(from, page.indexOf("</div>", from));
    }

    private void threeRows() {
        deliver(account,
                row(TransactionStatus.BOOKED, null, -300, "Card Oldest", "third", "C-3", DAY.minusDays(2)),
                row(TransactionStatus.BOOKED, null, -200, "Card Middle", "second", "C-2", DAY.minusDays(1)),
                row(TransactionStatus.BOOKED, null, -100, "Card Newest", "first", "C-1", DAY));
    }

    @Test
    void theCardShowsTheNewestInboxRowWithItsProgressAndOnlyThatRow() throws Exception {
        threeRows();

        String page = get("/review").body();

        assertThat(page).contains("<h2 id=\"current\"").contains("Card Newest").contains("1 of 3").contains("<progress max=\"3\" value=\"0\"")
                .doesNotContain("<tr id=\"review-")
                .contains("See all 3 as a list").contains("href=\"/review?view=list\"");
        // The other rows are only in "Up next" (issue #742), never on the card itself.
        assertThat(cardOf(page)).contains("Card Newest").doesNotContain("Card Middle").doesNotContain("Card Oldest");
        assertThat(get("/review?view=one&at=1").body()).contains("Card Middle").contains("2 of 3");
        assertThat(get("/review?view=one&at=-3").body()).as("a negative position is read as the first").contains("Card Newest").contains("1 of 3");
        assertThat(get("/review?view=one&at=x").body()).as("a position that is no number is read as the first").contains("Card Newest");
    }

    private static String cardOf(String page) {
        int from = page.indexOf("class=\"card one\"");
        assertThat(from).as("the card is on the page").isNotNegative();
        return page.substring(from, page.indexOf("</section>", from));
    }

    private static String upNextOf(String page) {
        int from = page.indexOf("class=\"card up-next\"");
        assertThat(from).as("Up next is on the page").isNotNegative();
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void upNextListsTheRowsAfterTheCurrentOneAsLinksAndIsAbsentAtTheLastPosition() throws Exception {
        threeRows();

        String first = upNextOf(get("/review?view=one&at=0").body());
        assertThat(first).contains("<h2 id=\"up-next\"").contains("Up next").contains("Card Middle").contains("Card Oldest")
                .doesNotContain("Card Newest").contains("href=\"/review?view=one&amp;at=1\"").contains("href=\"/review?view=one&amp;at=2\"");
        assertThat(get("/review?view=one&at=2").body()).as("nothing follows the last row").doesNotContain("up-next").contains("Card Oldest");
        assertThat(get("/review?view=one&at=9").body()).as("past the end").doesNotContain("up-next");
        assertThat(transactions.reviewInboxCount()).as("a GET stores nothing").isEqualTo(3);
    }

    @Test
    void upNextHoldsAtMostFourRows() throws Exception {
        for (int i = 0; i < 6; i++) {
            deliver(account, row(TransactionStatus.BOOKED, null, -100, "Up " + i, "d" + i, "U-" + i, DAY.minusDays(i)));
        }

        String page = get("/review?view=one&at=0").body();

        assertThat(upNextOf(page).split("up-next-row\"", -1).length - 1).isEqualTo(4);
        assertThat(upNextOf(page)).contains("Up 1").contains("Up 4").doesNotContain("Up 5");
    }

    @Test
    void doneTodayCountsTheAnswersOfTodayAndIsAbsentAtZero() throws Exception {
        threeRows();
        assertThat(get("/review?view=one&at=0").body()).doesNotContain("done today");

        post("/review/" + idOf("C-1") + "/category", Map.of("category", "none", "view", "one", "at", "0"));
        assertThat(cardOf(get("/review?view=one&at=0").body())).contains("1 done today")
                .as("the bar counts what was answered today, not the position in the list").contains("<progress max=\"3\" value=\"1\"");
        assertThat(cardOf(get("/review?view=one&at=1").body())).as("Skip for now is no answer").contains("<progress max=\"3\" value=\"1\"");

        get("/review?view=one&at=1");
        assertThat(get("/review?view=one&at=0").body()).as("Skip for now stores nothing").contains("1 done today");

        post("/review/" + idOf("C-2") + "/skip", Map.of("view", "one", "at", "0"));
        post("/review/" + idOf("C-3") + "/skip", Map.of("view", "one", "at", "0"));
        String ended = get("/review?view=one&at=0").body();
        assertThat(ended).as("the empty inbox shows the count").contains("3 done today");
    }

    @Test
    void doneTodayAlsoShowsInTheEndedStateAndOnlyAnswersOfTodayCount() throws Exception {
        threeRows();
        post("/review/" + idOf("C-1") + "/skip", Map.of("view", "one", "at", "0"));
        jdbc.sql("update transaction_review_skip set set_at = '2000-01-01T10:00:00Z'").update();
        assertThat(get("/review?view=one&at=0").body()).as("an answer of another day").doesNotContain("done today");

        post("/review/" + idOf("C-2") + "/skip", Map.of("view", "one", "at", "0"));
        assertThat(get("/review?view=one&at=5").body()).as("ended state: past the last row").contains("You went through all of them").contains("1 done today");
    }

    /**
     * Issue #839: the card and the ended state both write {@code id="current"} (the heading, or the section when nothing is left); {@code app.js}, the focus
     * after an answer and the ring rule depend on the id being on one element only, so each state has exactly one, with the tabindex that focus needs.
     */
    @Test
    void theCardAndTheEndedStateEachHaveExactlyOneElementWithTheIdCurrent() throws Exception {
        threeRows();
        String card = get("/review?view=one&at=0").body();
        assertThat(card.split("id=\"current\"", -1).length - 1).as("ids on the card").isEqualTo(1);
        assertThat(card).contains("<h2 id=\"current\" class=\"one-who\" tabindex=\"-1\">");

        String ended = get("/review?view=one&at=5").body();
        assertThat(ended.split("id=\"current\"", -1).length - 1).as("ids on the ended state").isEqualTo(1);
        assertThat(ended).contains("<section id=\"current\" class=\"card one\" tabindex=\"-1\"");
    }

    @Test
    void theViewIsChosenByTheAddressThenByTheListsOwnParametersThenByTheRememberedCookie() throws Exception {
        threeRows();

        HttpResponse<String> list = get("/review?view=list");
        assertThat(list.headers().allValues("Set-Cookie")).anyMatch(c -> c.startsWith("review-view=list") && c.contains("Path=/review") && c.contains("HttpOnly")
                && c.contains("SameSite=Strict") && c.contains("Max-Age="));
        assertThat(list.body()).contains("<tr id=\"review-");
        assertThat(getWithCookie("/review", "review-view=list").body()).as("the remembered list").contains("<tr id=\"review-").doesNotContain("<h2 id=\"current\"");
        assertThat(getWithCookie("/review", "review-view=one").body()).contains("<h2 id=\"current\"");
        assertThat(get("/review").headers().allValues("Set-Cookie")).as("nothing is remembered until a view is chosen").noneMatch(c -> c.startsWith("review-view"));

        HttpResponse<String> one = getWithCookie("/review?view=one", "review-view=list");
        assertThat(one.headers().allValues("Set-Cookie")).anyMatch(c -> c.startsWith("review-view=one"));
        assertThat(one.body()).as("the address wins over the cookie").contains("<h2 id=\"current\"");
        for (String own : List.of("/review?page=0", "/review?set=1", "/review?left=1", "/review?caught=1")) {
            assertThat(getWithCookie(own, "review-view=one").body()).as(own + " is a link of the list").contains("<tr id=\"review-").doesNotContain("<h2 id=\"current\"");
        }
        assertThat(getWithCookie("/review", "review-view=junk").body()).as("a cookie that is neither is ignored").contains("<h2 id=\"current\"");
    }

    @Test
    void acceptingTheSuggestionFromTheCardStoresTheChoiceReturnsToTheSamePositionAndSaysWhatWasDone() throws Exception {
        history("Corner Grocery", "CA-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "CA-A", DAY),
                row(TransactionStatus.BOOKED, null, -500, "Example Gym", "next", "CA-B", DAY.minusDays(1)));
        long a = idOf("CA-A");
        long groceries = categoryByName("Groceries");

        String card = get("/review?view=one&at=0").body();
        assertThat(card).contains("Yes, Groceries").contains("class=\"filled one-yes\"").contains("name=\"category\" value=\"" + groceries + "\"")
                .contains("name=\"view\" value=\"one\"").contains("name=\"at\" value=\"0\"");
        assertThat(categories.assignment(a).how()).as("a GET sets nothing").isNotEqualTo(finances.categories.Assignment.How.HAND);
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);

        HttpResponse<String> answered = post("/review/" + a + "/category", Map.of("category", String.valueOf(groceries), "view", "one", "at", "0"));

        assertThat(answered.statusCode()).isEqualTo(302);
        assertThat(location(answered)).endsWith("/review?view=one&at=0&done=" + a);
        assertThat(categories.assignment(a).how()).isEqualTo(finances.categories.Assignment.How.HAND);
        String next = get("/review?view=one&at=0&done=" + a).body();
        assertThat(next).contains("role=\"status\"").contains("Corner Grocery: Groceries").contains("Make it a rule").contains("href=\"/review?page=0&amp;offer=" + a + "\"")
                .contains("Example Gym").contains("1 of 1");
    }

    @Test
    void theStatusLineOffersNoRuleWhenNoneIsOfferedAndTheListPostsKeepTheirRedirects() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -100, null, "nameless", "CB-A", DAY), row(TransactionStatus.BOOKED, null, -200, "Example Gym", "x", "CB-B", DAY.minusDays(1)));
        long a = idOf("CB-A");
        post("/review/" + a + "/category", Map.of("category", String.valueOf(categoryByName("Groceries")), "view", "one", "at", "0"));

        assertThat(get("/review?view=one&at=0&done=" + a).body()).contains("role=\"status\"").doesNotContain("Make it a rule");
        long b = idOf("CB-B");
        HttpResponse<String> fromList = post("/review/" + b + "/category", Map.of("category", String.valueOf(categoryByName("Groceries")), "page", "0"));
        assertThat(location(fromList)).endsWith("/review?page=0&offer=" + b + "#offer");
    }

    @Test
    void everyAnswerOfTheCardReturnsToTheSamePositionNoCategoryAndLeaveUncategorisedToo() throws Exception {
        threeRows();
        long newest = idOf("C-1");
        long middle = idOf("C-2");

        HttpResponse<String> none = post("/review/" + newest + "/category", Map.of("category", "none", "view", "one", "at", "0"));
        assertThat(location(none)).endsWith("/review?view=one&at=0&done=" + newest);
        assertThat(categories.assignment(newest).how()).isEqualTo(finances.categories.Assignment.How.NONE_BY_HAND);
        assertThat(get("/review?view=one&at=0&done=" + newest).body()).contains("Card Newest: no category").contains("Card Middle");

        HttpResponse<String> left = post("/review/" + middle + "/skip", Map.of("view", "one", "at", "0"));
        assertThat(location(left)).endsWith("/review?view=one&at=0&done=" + middle);
        assertThat(categories.skipped(middle)).isTrue();
        assertThat(get("/review?view=one&at=0&done=" + middle).body()).contains("Card Middle: left uncategorised").contains("Card Oldest");

        HttpResponse<String> plain = post("/review/" + idOf("C-3") + "/skip", Map.of("page", "0"));
        assertThat(location(plain)).as("from the list nothing changes").endsWith("/review?page=0");
    }

    @Test
    void anErrorOnTheCardShowsTheCardAgainWithTheErrorAndStoresNothing() throws Exception {
        threeRows();
        long id = idOf("C-1");

        HttpResponse<String> refused = post("/review/" + id + "/category", Map.of("category", "abc", "view", "one", "at", "0"));

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("role=\"alert\"").contains("<h2 id=\"current\"").contains("Card Newest");
        assertThat(transactions.reviewInboxCount()).isEqualTo(3);
    }

    @Test
    void skipForNowIsALinkToTheNextPositionAndStoresNothing() throws Exception {
        threeRows();
        long before = jdbc.sql("select (select count(*) from transaction_category) + (select count(*) from transaction_review_skip) + (select count(*) from transaction_no_category)")
                .query(Long.class).single();

        String card = get("/review?view=one&at=0").body();
        assertThat(card).contains("href=\"/review?view=one&amp;at=1\"").contains("Skip for now");
        assertThat(get("/review?view=one&at=1").body()).contains("Card Middle");

        long after = jdbc.sql("select (select count(*) from transaction_category) + (select count(*) from transaction_review_skip) + (select count(*) from transaction_no_category)")
                .query(Long.class).single();
        assertThat(after).isEqualTo(before);
        assertThat(transactions.reviewInboxCount()).isEqualTo(3);
    }

    @Test
    void theCardOffersAtMostSixCategoriesWithoutTheSuggestedOneAndNothingIsChosenAhead() throws Exception {
        history("Corner Grocery", "PI-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Corner Grocery", "weekly", "PI-A", DAY));
        long groceries = categoryByName("Groceries");

        String card = get("/review?view=one&at=0").body();
        int from = card.indexOf("class=\"one-pills\"");
        String pills = card.substring(from, card.indexOf("</form>", from));

        assertThat(pills).contains("Or choose another").doesNotContain("value=\"" + groceries + "\"");
        assertThat(pills.split("class=\"pill\"", -1).length - 1).isBetween(1, 6);
        assertThat(card).contains("All categories…").doesNotContain(" selected");
    }

    @Test
    void withoutASuggestionTheButtonsAreNotCalledAnotherChoice() throws Exception {
        history("Corner Grocery", "PN-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -1234, "Example Landlord", "new", "PN-A", DAY));

        assertThat(get("/review?view=one&at=0").body()).contains("class=\"one-pills\"").contains("Choose a category").doesNotContain("Or choose another");
    }

    @Test
    void aTransferRowOnTheCardHasNoCategoryButtonsAndNoSuggestionButKeepsSkipAndLeaveUncategorised() throws Exception {
        history("Corner Grocery", "TR-H1", DAY.minusDays(40), "Groceries");
        deliver(account, row(TransactionStatus.BOOKED, null, -700, "Corner Grocery", "own transfer", "TR-A", DAY));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(idOf("TR-A")).update();

        String card = get("/review?view=one&at=0").body();

        assertThat(card).contains("transfer between your own accounts").contains("Skip for now").contains("Leave uncategorised")
                .doesNotContain("class=\"one-pills\"").doesNotContain("Yes, ").doesNotContain("It is a transfer").doesNotContain("Split it");
    }

    @Test
    void theEndStatesSayThereIsNothingOrThatEverythingWasGoneThrough() throws Exception {
        String empty = get("/review?view=one").body();
        assertThat(empty).contains("Nothing to review").doesNotContain("<h2 id=\"current\"").doesNotContain("class=\"progress\"").contains("Back to Today");

        threeRows();
        String past = get("/review?view=one&at=7").body();
        assertThat(past).contains("You went through all of them. 3 transactions still wait.").contains("Start again").contains("href=\"/review?view=one&amp;at=0\"")
                .doesNotContain("class=\"progress\"");
    }

    @Test
    void theFourTabsShowTheirCountsAndExactlyOneIsCurrentOnEachRoute() throws Exception {
        threeRows();
        Map<String, String> routes = Map.of("/review", "Categorise", "/review?view=list", "Categorise", "/review/transfers", "Transfers",
                "/review/fixed-costs", "Fixed costs", "/review/income", "Income");
        for (Map.Entry<String, String> route : routes.entrySet()) {
            HttpResponse<String> page = get(route.getKey());
            assertThat(page.statusCode()).as(route.getKey()).isEqualTo(200);
            String tabs = tabsOf(page.body());
            assertThat(tabs).as(route.getKey()).contains("Categorise").contains("Transfers").contains("Fixed costs").contains("Income").contains("3 waiting");
            assertThat(tabs.split("aria-current=\"page\"", -1).length - 1).as(route.getKey()).isEqualTo(1);
            assertThat(tabs).as(route.getKey()).containsPattern("aria-current=\"page\"><span>" + route.getValue() + "</span>");
            assertThat(page.body()).contains("<h1>To do</h1>").contains("<span class=\"menu-count\"><span>3</span>");
        }
        String nothing = get("/review/transfers").body();
        assertThat(nothing).contains("No possible transfers wait for you.").doesNotContain("Look at the possible transfers")
                .contains("href=\"/transfers/proposals\"");
        assertThat(get("/review/fixed-costs").body()).contains("No fixed cost needs a look.");
        assertThat(get("/review/income").body()).contains("No possible income source waits for you.");
    }

    @Test
    void theInboxStartLineAndTheOlderRowsLinkAreOnBothViews() throws Exception {
        jdbc.sql("update review_inbox_start set start_date = ? where id = 1").param(DAY.minusDays(5).toString()).update();
        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Card Newest", "new", "OL-1", DAY),
                row(TransactionStatus.BOOKED, null, -100, "Card Ancient", "old", "OL-2", DAY.minusDays(30)));

        for (String path : List.of("/review?view=one", "/review?view=list")) {
            assertThat(get(path).body()).as(path).contains("1 older row is not categorised").contains("href=\"/history-cleanup\"")
                    .contains("Change the day the inbox starts").contains("Transactions booked from " + longDate(DAY.minusDays(5)) + " on are in the inbox.");
        }
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        for (String path : List.of("/review?view=one", "/review?view=list")) {
            assertThat(get(path).body()).as(path).doesNotContain("older row");
        }
    }

    @Test
    void aVeryLongDescriptionIsCutOffOnTheCardToo() throws Exception {
        String longText = "x".repeat(200);
        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Long Description Shop", longText, "LD-1", DAY));

        String card = get("/review?view=one").body();

        assertThat(card).contains("<details class=\"clip muted\"><summary><span class=\"clip-text\">" + longText + "</span></summary></details>");
    }

    @Test
    void severalRowsOfOneCounterpartyAreOfferedOnceAboveTheCardAndTwoRowsAreNot() throws Exception {
        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Group Shop", "a", "GR-1", DAY), row(TransactionStatus.BOOKED, null, -100, "Group Shop", "b", "GR-2", DAY.minusDays(1)));
        assertThat(get("/review?view=one").body()).doesNotContain("quick-win");

        deliver(account, row(TransactionStatus.BOOKED, null, -100, "Group Shop", "c", "GR-3", DAY.minusDays(2)));
        String card = get("/review?view=one").body();

        assertThat(card).contains("3 rows from Group Shop.").contains("href=\"/review/counterparty/" + idOf("GR-1") + "\"");
        assertThat(card.split("quick-win", -1).length - 1).isEqualTo(1);
    }

    @Test
    void theInboxCanBeReadOneRowAtAPositionInTheOrderOfThePage() throws Exception {
        threeRows();

        assertThat(transactions.reviewInboxAt(0).orElseThrow().id()).isEqualTo(idOf("C-1"));
        assertThat(transactions.reviewInboxAt(2).orElseThrow().id()).isEqualTo(idOf("C-3"));
        assertThat(transactions.reviewInboxAt(-5).orElseThrow().id()).as("a negative position is the first").isEqualTo(idOf("C-1"));
        assertThat(transactions.reviewInboxAt(3)).isEmpty();
        categories.skip(idOf("C-1"));
        assertThat(transactions.reviewInboxAt(0).orElseThrow().id()).as("a row that left the inbox is gone from it").isEqualTo(idOf("C-2"));
    }

    @Test
    void theGroupOfProposedTransfersAboveTheCardLeadsToTheTransfersTabOfToDo() throws Exception {
        long savings = accounts.addManual("Review Savings", Scope.PRIVATE, Kind.SAVINGS, "").id();
        deliver(account, row(TransactionStatus.BOOKED, null, -10000, "Sam Voorbeeld", "move", "GT-OUT", DAY));
        deliver(savings, row(TransactionStatus.BOOKED, null, 10000, "Sam Voorbeeld", "move", "GT-IN", DAY.plusDays(1)));

        String card = get("/review?view=one").body();

        assertThat(card).contains("quick-win").contains("href=\"/review/transfers\"").doesNotContain("href=\"/transfers/proposals\"");
    }

    @Test
    void theCardLinksToTheSplitAndTheTransferMarkWithItsPositionAndAfterEachTheNextCardSaysWhatWasStored() throws Exception {
        threeRows();
        long newest = idOf("C-1");
        long middle = idOf("C-2");

        String card = get("/review?view=one&at=1").body();
        long shown = middle;
        assertThat(card).contains("href=\"/transactions/" + shown + "/split?from=todo&amp;at=1\"")
                .contains("href=\"/transactions/" + shown + "?from=todo&amp;at=1#transfer\"");

        String splitForm = get("/transactions/" + newest + "/split?from=todo&at=0").body();
        assertThat(splitForm).contains("name=\"from\" value=\"todo\"");
        HttpResponse<String> split = postRaw("/transactions/" + newest + "/split", "category=" + categoryByName("Groceries") + "&amount=0.60&note=&category="
                + categoryByName("Shopping") + "&amount=0.40&note=&from=todo&at=0");
        assertThat(location(split)).endsWith("/review?view=one&at=0&done=" + newest);
        assertThat(transactions.reviewInboxCount()).as("a split leaves the inbox").isEqualTo(2);
        assertThat(get("/review?view=one&at=0&done=" + newest).body()).contains("role=\"status\"").contains("Card Newest: split").contains("Card Middle")
                .doesNotContain("Make it a rule");

        HttpResponse<String> marked = post("/transactions/" + middle + "/transfer", Map.of("from", "todo", "at", "0"));
        assertThat(location(marked)).endsWith("/review?view=one&at=1&done=" + middle);
        String next = get("/review?view=one&at=1&done=" + middle).body();
        assertThat(next).contains("Card Middle: marked as a transfer").contains("Card Oldest").doesNotContain("Make it a rule");
        assertThat(get("/review?view=one&at=0").body()).as("the marked row stays in the inbox and shows as a transfer")
                .contains("This looks like a transfer").contains("href=\"/transactions/" + middle + "?from=todo&amp;at=0\"");
        assertThat(get("/review?view=one&at=0&done=" + idOf("C-3")).body()).as("a row with nothing stored shows no line").doesNotContain("role=\"status\"");
    }
}
