package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.Category;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The categories, rules and apply pages and the category on the transaction pages, through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CategoriesPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-categories");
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
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postRaw(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private long categoryId(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).map(Category::id).findFirst().orElseThrow();
    }

    private long deliverOne(long account, String counterparty, String description, long cents, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 10, 10), null, cents, "EUR", counterparty,
                "NL10SHOP0000000101", description, TransactionStatus.BOOKED, reference, "raw")));
        return transactions.forAccount(account, 0).items().stream().filter(t -> reference.equals(t.reference())).findFirst().orElseThrow().id();
    }

    // ----- the inbox start date (issue #309)

    @Test
    void theInboxStartDateIsShownOnTheCategoriesPageAndSavedFromThere() throws Exception {
        assertThat(get("/categories").body()).contains("id=\"inbox-start\"").contains("name=\"date\"").contains("action=\"/categories/inbox-start\"");

        HttpResponse<String> saved = post("/categories/inbox-start", Map.of("date", "2026-02-01"));

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/categories?inboxStart=saved#inbox-start");
        assertThat(get("/categories").body()).contains("value=\"2026-02-01\"");
        assertThat(get("/categories?inboxStart=saved").body()).contains("The inbox start date was saved.");
        assertThat(jdbc.sql("select changed_at from review_inbox_start").query(String.class).single()).isNotBlank();
    }

    @Test
    void anEmptyUnreadableOrFutureInboxStartDateIsRefusedAndStoresNothing() throws Exception {
        post("/categories/inbox-start", Map.of("date", "2026-03-01"));
        String future = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(2).toString();

        for (String bad : new String[] {"", "garbage", "2026-13-45", future}) {
            HttpResponse<String> refused = post("/categories/inbox-start", Map.of("date", bad));

            assertThat(refused.statusCode()).as(bad).isEqualTo(400);
            assertThat(refused.body()).as(bad).contains("Nothing was saved.").contains("id=\"inbox-start-error\"").contains("aria-describedby=\"inbox-start-error\"");
            assertThat(jdbc.sql("select start_date from review_inbox_start").query(String.class).single()).as(bad).isEqualTo("2026-03-01");
        }
        assertThat(post("/categories/inbox-start", Map.of()).statusCode()).isEqualTo(400);
    }

    // ----- categories

    @Test
    void theCategoriesPageListsTheStarterSetAndANewCategoryCanBeAddedRenamedArchivedAndDeleted() throws Exception {
        String page = get("/categories").body();
        assertThat(page).contains("Groceries").contains("Eating out").contains("Business costs").contains("Both scopes");
        assertThat(page).contains("aria-label=\"Pages of Settings\"").contains("href=\"/settings/sources\"").contains("href=\"/history-cleanup\"");

        assertThat(post("/categories", Map.of("name", "Page pets", "scope", "private")).statusCode()).isEqualTo(302);
        long id = categoryId("Page pets");
        assertThat(get("/categories").body()).contains("Page pets");
        assertThat(post("/categories/" + id + "/rename", Map.of("name", "Page pet care")).statusCode()).isEqualTo(302);
        assertThat(post("/categories/" + id + "/archive", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/categories").body()).contains("Page pet care").contains("archived");
        assertThat(post("/categories/" + id + "/unarchive", Map.of()).statusCode()).isEqualTo(302);
        assertThat(post("/categories/" + id + "/delete", Map.of()).statusCode()).isEqualTo(302);
        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Page pet care");
    }

    @Test
    void aTakenNameAndAnArchivingThatARuleBlocksShowTheirReasonAndChangeNothing() throws Exception {
        HttpResponse<String> taken = post("/categories", Map.of("name", "GROCERIES", "scope", ""));
        assertThat(taken.statusCode()).isEqualTo(200);
        assertThat(taken.body()).contains("Another category already has this name");

        long id = categories.add("Page blocked", null).id();
        categories.addRule(new CategoryService.RuleInput("pageblocked", null, null, null, null, null, id));
        HttpResponse<String> blocked = post("/categories/" + id + "/archive", Map.of());
        assertThat(blocked.statusCode()).isEqualTo(200);
        assertThat(blocked.body()).contains("still used");
        assertThat(categories.category(id).archived()).isFalse();
        assertThat(get("/categories").body()).doesNotContain("href=\"/categories/" + id + "/delete\"");
    }

    @Test
    void mergingShowsWhatMovesRefusesTheOtherScopeAndMovesTheRest() throws Exception {
        long from = categories.add("Page merge from", Scope.PRIVATE).id();
        long to = categories.add("Page merge to", null).id();
        long account = accounts.addManual("Merge Account", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004").id();
        long tx = deliverOne(account, "Corner Grocery", "merge me", -100, "MERGE-1");
        categories.setHand(tx, from);

        String page = get("/categories/" + from + "/merge").body();
        assertThat(page).contains("Merge a category").contains("Transactions you gave this category that move: 1").contains("Page merge to");
        assertThat(page).doesNotContain("Business costs");

        assertThat(page).doesNotContain("aria-invalid").doesNotContain("field-error");
        HttpResponse<String> otherScope = post("/categories/" + from + "/merge", Map.of("target", String.valueOf(categoryId("Business costs"))));
        assertThat(otherScope.statusCode()).isEqualTo(200);
        FieldErrorsPagesTest.assertNamesField(otherScope, "target");
        assertThat(otherScope.body()).contains("aria-describedby=\"target-hint target-error\"");
        FieldErrorsPagesTest.assertNamesField(post("/categories/" + from + "/merge", Map.of("target", "abc")), "target");
        FieldErrorsPagesTest.assertNamesField(post("/categories/" + from + "/merge", Map.of("target", String.valueOf(from))), "target");
        assertThat(categories.category(from).name()).isEqualTo("Page merge from");
        assertThat(post("/categories/" + from + "/merge", Map.of("target", String.valueOf(to))).statusCode()).isEqualTo(302);
        assertThat(categories.assignment(tx).categoryName()).isEqualTo("Page merge to");
    }

    @Test
    void aCategoryOfASplitPartShowsItsUseCannotBeDeletedAndMergingShowsAndMovesThePart() throws Exception {
        long used = categories.add("Page split used", Scope.PRIVATE).id();
        long to = categories.add("Page split target", null).id();
        long account = accounts.addManual("Split Merge Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        long tx = deliverOne(account, "Corner Grocery", "split me", -1000, "SPLIT-1");
        categories.setSplit(tx, List.of(new finances.categories.SplitParts.Row(String.valueOf(used), "4.00", ""),
                new finances.categories.SplitParts.Row(String.valueOf(categoryId("Groceries")), "", "")));

        String page = get("/categories").body();
        assertThat(page).contains("Parts of splits: 1");
        assertThat(page).doesNotContain("href=\"/categories/" + used + "/delete\"").doesNotContain("action=\"/categories/" + used + "/delete\"");
        assertThat(post("/categories/" + used + "/delete", Map.of()).statusCode()).isEqualTo(200);
        assertThat(get("/categories/" + used + "/merge").body()).contains("Parts of splits that move: 1");

        assertThat(post("/categories/" + used + "/merge", Map.of("target", String.valueOf(to))).statusCode()).isEqualTo(302);

        assertThat(categories.split(tx).orElseThrow().parts().getFirst().categoryName()).isEqualTo("Page split target");
    }

    @Test
    void theLineOfACategoryCountsTheTransactionsThatShowItAndNeverSaysNotUsedForOneWithARule() throws Exception {
        long counted = categories.add("Page line counted", Scope.PRIVATE).id();
        long ruled = categories.add("Page line ruled", Scope.PRIVATE).id();
        long account = accounts.addManual("Line Count Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        categories.setHand(deliverOne(account, "Corner Grocery", "count me", -1000, "LINE-1"), counted);
        categories.setSplit(deliverOne(account, "Corner Grocery", "two parts", -1000, "LINE-2"),
                List.of(new finances.categories.SplitParts.Row(String.valueOf(counted), "4.00", ""), new finances.categories.SplitParts.Row(String.valueOf(counted), "", "")));
        categories.addRule(new CategoryService.RuleInput("line rule without a match", null, null, null, null, null, ruled));

        String page = get("/categories").body();
        assertThat(line(page, counted)).contains("Page line counted").as("one by hand, and one split in two parts of the same category").contains(">2 transactions<");
        assertThat(line(page, ruled)).contains("Page line ruled").contains(">no transactions<");
        assertThat(page).contains("Rules: 1.");
    }

    /** The closed line of a category: what shows before it is opened. */
    private static String line(String page, long category) {
        String row = page.substring(page.indexOf("id=\"category-" + category + "\""));
        return row.substring(0, row.indexOf("</summary>"));
    }

    // ----- rules

    @Test
    void aRuleCanBeAddedEditedMovedAndDeletedThroughItsPagesAndAnInvalidOneStoresNothing() throws Exception {
        long before = categories.rules().size();
        long groceries = categoryId("Groceries");

        HttpResponse<String> bad = post("/rules", Map.of("counterparty", "", "iban", "NOT AN IBAN", "words", "", "category", String.valueOf(groceries)));
        assertThat(bad.statusCode()).isEqualTo(200);
        assertThat(bad.body()).contains("not an IBAN");
        HttpResponse<String> empty = post("/rules", Map.of("counterparty", "", "iban", "", "words", "", "category", String.valueOf(groceries)));
        assertThat(empty.body()).contains("Fill in at least one");
        assertThat(categories.rules()).hasSize((int) before);

        HttpResponse<String> added = post("/rules", Map.of("counterparty", "pagerule shop", "iban", "", "words", "weekly", "account", "", "scope", "",
                "direction", "out", "category", String.valueOf(groceries)));
        assertThat(added.statusCode()).isEqualTo(302);
        long id = categories.rules().getLast().id();
        assertThat(added.headers().firstValue("Location").orElse("")).endsWith("/rules#rule-" + id);
        String page = get("/rules").body();
        assertThat(page).contains("id=\"rule-" + id + "\"").contains("counterparty contains &quot;pagerule shop&quot;")
                .contains("description has all the words &quot;weekly&quot;").contains("outgoing").contains("sets Groceries");

        assertThat(get("/rules/" + id + "/edit").body()).contains("pagerule shop");
        assertThat(post("/rules/" + id, Map.of("counterparty", "pagerule store", "iban", "", "words", "", "direction", "",
                "category", String.valueOf(groceries))).statusCode()).isEqualTo(302);
        assertThat(categories.rule(id).counterparty()).isEqualTo("pagerule store");

        long other = categories.addRule(new CategoryService.RuleInput("pagerule other", null, null, null, null, null, groceries)).id();
        assertThat(post("/rules/" + other + "/up", Map.of()).statusCode()).isEqualTo(302);
        assertThat(categories.rules().stream().map(r -> r.id()).toList()).containsSubsequence(other, id);

        assertThat(get("/rules/" + id + "/delete").body()).contains("This rule set the category of 0 transactions");
        assertThat(post("/rules/" + id + "/delete", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/rules/" + id + "/edit").statusCode()).isEqualTo(404);
    }

    @Test
    void theRuleFormShowsTheHintFieldKeepsItOnSaveAndEditAndShowsATypedHintAgainWhenRefused() throws Exception {
        long groceries = categoryId("Groceries");
        assertThat(get("/rules/new").body()).contains("name=\"hint\"").contains("Category hint of the bookkeeping tool is");

        HttpResponse<String> hintOnly = post("/rules", Map.of("counterparty", "", "iban", "", "words", "", "hint", "Fresh Food",
                "category", String.valueOf(groceries)));
        assertThat(hintOnly.statusCode()).isEqualTo(200);
        assertThat(hintOnly.body()).contains("Fill in at least one").contains("value=\"Fresh Food\"");

        HttpResponse<String> added = post("/rules", Map.of("counterparty", "hintrule shop", "iban", "", "words", "", "hint", "Fresh Food",
                "category", String.valueOf(groceries)));
        assertThat(added.statusCode()).isEqualTo(302);
        long id = categories.rules().getLast().id();
        assertThat(categories.rule(id).categoryHint()).isEqualTo("fresh food");
        assertThat(get("/rules").body()).contains("category hint of the bookkeeping tool is &quot;fresh food&quot;");
        assertThat(get("/rules/" + id + "/edit").body()).contains("value=\"fresh food\"");

        assertThat(post("/rules/" + id, Map.of("counterparty", "hintrule shop", "iban", "", "words", "", "hint", "",
                "category", String.valueOf(groceries))).statusCode()).isEqualTo(302);
        assertThat(categories.rule(id).categoryHint()).isNull();
    }

    @Test
    void theRuleDeletePageLeavesATransferOutOfTheCountOfWhatTheRuleSet() throws Exception {
        long account = accounts.addManual("Rule Count Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        long rule = categories.addRule(new CategoryService.RuleInput("rulecount shop", null, null, null, null, null, categoryId("Groceries"))).id();
        deliverOne(account, "Rulecount Shop", "ordinary", -1234, "RC-1");
        long transfer = deliverOne(account, "Rulecount Shop", "moved", -1000, "RC-2");
        categories.categoriseNew();
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();

        assertThat(get("/rules/" + rule + "/delete").body()).contains("This rule set the category of 1 transactions");
    }

    // ----- a category on the transaction pages

    @Test
    void aTransactionShowsItsCategoryAndHowItWasSetAndTheOwnerCanChooseAndRemoveIt() throws Exception {
        long account = accounts.addManual("Category Account", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        long rule = categories.addRule(new CategoryService.RuleInput("pagecat shop", null, null, null, null, null, categoryId("Groceries"))).id();
        long ruled = deliverOne(account, "Pagecat Shop", "from a rule", -1234, "CAT-1");
        long plain = deliverOne(account, "Pagecat Other", "no rule", -500, "CAT-2");
        categories.categoriseNew();

        String ruledPage = get("/transactions/" + ruled).body();
        assertThat(ruledPage).contains("Groceries").contains("set by a rule").contains("href=\"/rules#rule-" + rule + "\"")
                .contains("counterparty contains &quot;pagecat shop&quot;");
        String plainPage = get("/transactions/" + plain).body();
        assertThat(plainPage).contains("No category");
        assertThat(plainPage).contains("Eating out").doesNotContain("Business costs");

        assertThat(post("/transactions/" + plain + "/category", Map.of("category", String.valueOf(categoryId("Eating out")))).statusCode()).isEqualTo(302);
        String chosen = get("/transactions/" + plain).body();
        assertThat(chosen).contains("Eating out").contains("set by you").contains("Remove my choice");
        String list = get("/accounts/" + account).body();
        assertThat(list).contains("set by you").contains("set by a rule");

        HttpResponse<String> refused = post("/transactions/" + plain + "/category", Map.of("category", String.valueOf(categoryId("Business costs"))));
        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("does not fit here");
        assertThat(categories.assignment(plain).categoryName()).isEqualTo("Eating out");
        assertThat(post("/transactions/" + plain + "/category", Map.of("category", "abc")).body()).contains("choose a category");

        assertThat(post("/transactions/" + plain + "/category/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + plain).body()).contains("No category");
        assertThat(post("/transactions/999999/category", Map.of("category", "1")).statusCode()).isEqualTo(404);
    }

    @Test
    void theCategoryFilterListsAndTotalsExactlyTheMatchingRowsAndAnUnreadableValueShowsItsErrorAndNoList() throws Exception {
        long account = accounts.addManual("Filter Account", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002").id();
        long marker = categories.add("Page filter marker", null).id();
        long one = deliverOne(account, "Pagefilter Alpha", "alpha row", -100, "FIL-1");
        deliverOne(account, "Pagefilter Beta", "beta row", -200, "FIL-2");
        categories.setHand(one, marker);

        String byCategory = get("/transactions?category=" + marker).body();
        assertThat(byCategory).contains("Pagefilter Alpha").doesNotContain("Pagefilter Beta").contains("1 transaction").contains("category Page filter marker");
        String none = get("/transactions?category=none&q=Pagefilter").body();
        assertThat(none).contains("Pagefilter Beta").doesNotContain("Pagefilter Alpha").contains("not categorised");
        HttpResponse<String> unreadable = get("/transactions?category=abc");
        assertThat(unreadable.statusCode()).isEqualTo(200);
        assertThat(unreadable.body()).contains("Category: choose a category").doesNotContain("Pagefilter");
        assertThat(get("/transactions?category=999999").body()).doesNotContain("Pagefilter");
        assertThat(get("/transactions").body()).contains("name=\"category\"").contains("Page filter marker");
    }

    // ----- applying the rules

    @Test
    void applyingShowsAPreviewFirstWritesNothingOnAGetAndRefusesAStalePreview() throws Exception {
        long account = accounts.addManual("Apply Account", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003").id();
        long tx = deliverOne(account, "Pageapply Shop", "apply row", -300, "APP-1");
        categories.categoriseNew();
        long rule = categories.addRule(new CategoryService.RuleInput("pageapply shop", null, null, null, null, null, categoryId("Shopping"))).id();

        String preview = get("/rules/apply").body();
        assertThat(preview).contains("What would change").contains("Get a category:").contains("Left alone, chosen by you:");
        assertThat(categories.assignment(tx).has()).isFalse();
        String fingerprint = categories.preview().fingerprint();
        assertThat(preview).contains(fingerprint);

        categories.addRule(new CategoryService.RuleInput("pageapply nothing", null, null, null, null, null, categoryId("Shopping")));
        HttpResponse<String> stale = post("/rules/apply", Map.of("fingerprint", fingerprint));
        assertThat(stale.statusCode()).isEqualTo(200);
        assertThat(stale.body()).contains("The rules changed since this preview");
        assertThat(categories.assignment(tx).has()).isFalse();

        HttpResponse<String> done = post("/rules/apply", Map.of("fingerprint", categories.preview().fingerprint()));
        assertThat(done.body()).contains("transactions were changed");
        assertThat(categories.assignment(tx).categoryName()).isEqualTo("Shopping");
        assertThat(categories.assignment(tx).ruleId()).isEqualTo(rule);
    }

    // ----- rules that never match after a scope change (issue #359)

    @Test
    void theRulesPageFlagsARuleWhoseAccountIsNowOfTheOtherScopeAndTheFlagGoesWhenItIsFixedAndSavingItUnchangedIsRefused() throws Exception {
        long account = accounts.addManual("Flag Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        long rule = categories.addRule(new CategoryService.RuleInput("flagrule shop", null, null, account, null, null, categoryId("Groceries"))).id();
        assertThat(get("/rules").body()).doesNotContain("Never matches").doesNotContain("never match");

        accounts.update(account, "Flag Account", Scope.BUSINESS, Kind.CURRENT, "");

        String flagged = get("/rules").body();
        assertThat(flagged).contains("Never matches: its account is now of the other scope. Edit or delete it.");
        assertThat(flagged).containsPattern("\\d+ rules? never match");
        HttpResponse<String> refused = post("/rules/" + rule, Map.of("counterparty", "flagrule shop", "iban", "", "words", "", "account", String.valueOf(account),
                "scope", "", "direction", "", "category", String.valueOf(categoryId("Groceries"))));
        assertThat(refused.body()).contains("this account is of a scope the category does not fit. Nothing was saved.");
        assertThat(categories.rule(rule).accountId()).isEqualTo(account);

        assertThat(post("/rules/" + rule, Map.of("counterparty", "flagrule shop", "iban", "", "words", "", "account", "", "scope", "", "direction", "",
                "category", String.valueOf(categoryId("Groceries")))).statusCode()).isEqualTo(302);
        assertThat(get("/rules").body()).doesNotContain("Never matches");
    }
    // ----- removing the account limit of the rules that never match (issue #537)

    @Test
    void theClearLimitsPageListsTheFlaggedRulesWritesNothingOnGetAndThePostRemovesTheirLimitOnlyWhenTheListIsTheOneShown() throws Exception {
        long account = accounts.addManual("Clear Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        long rule = categories.addRule(new CategoryService.RuleInput("clearrule shop", null, null, account, null, null, categoryId("Groceries"))).id();
        assertThat(get("/rules/clear-limits").body()).doesNotContain("clearrule shop");
        accounts.update(account, "Clear Account", Scope.BUSINESS, Kind.CURRENT, "");

        assertThat(get("/rules").body()).contains("Remove the account limit of the rules that never match");
        String page = get("/rules/clear-limits").body();
        assertThat(page).contains("Remove the account limit of the rules that never match").contains("clearrule shop").contains("Clear Account")
                .contains("Remove the account limit of these rules").contains("so it can catch more than before").contains("since that account changed between private and business");
        assertThat(categories.rule(rule).accountId()).isEqualTo(account);

        HttpResponse<String> stale = postRaw("/rules/clear-limits", "ids=" + rule + "&ids=999999");
        assertThat(stale.statusCode()).isEqualTo(200);
        assertThat(stale.body()).contains("The flagged rules changed since this page was shown");
        assertThat(categories.rule(rule).accountId()).isEqualTo(account);

        java.util.regex.Matcher ids = java.util.regex.Pattern.compile("name=\"ids\" value=\"(\\d+)\"").matcher(page);
        StringBuilder body = new StringBuilder();
        while (ids.find()) {
            body.append(body.length() == 0 ? "" : "&").append("ids=").append(ids.group(1));
        }
        HttpResponse<String> done = postRaw("/rules/clear-limits", body.toString());

        assertThat(done.statusCode()).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElse("")).contains("/rules?cleared=");
        assertThat(categories.rule(rule).accountId()).isNull();
        assertThat(categories.rule(rule).counterparty()).isEqualTo("clearrule shop");
        assertThat(get("/rules?cleared=1").body()).contains("The account limit of 1 rule was removed.");
        assertThat(get("/rules/clear-limits").body()).contains("Nothing to remove");
    }
}
