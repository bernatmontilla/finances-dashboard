package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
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
import java.util.Comparator;
import java.util.Map;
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

/** The purpose lines and the shared form style of the Settings group (issue #316), through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FormStylePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-formstyle");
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
    CategoryService categories;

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

    private long categoryId(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).map(Category::id).findFirst().orElseThrow();
    }

    private static Map<String, String> rule(String counterparty, String iban, String words) {
        return Map.of("counterparty", counterparty, "iban", iban, "words", words, "account", "", "scope", "", "direction", "", "category",
                "1");
    }

    // ----- the purpose line

    @Test
    void everyPageOfTheGroupStartsWithOneLineOnWhatItIsFor() throws Exception {
        long category = categories.categories().get(0).id();
        for (String path : new String[] {"/categories", "/rules", "/rules/new", "/rules/apply", "/transfers/own-ibans", "/transfers/proposals",
                "/categories/" + category + "/merge"}) {
            HttpResponse<String> page = get(path);

            assertThat(page.statusCode()).as(path).isEqualTo(200);
            assertThat(page.body()).as(path).containsPattern(Pattern.compile("(?s)</h1>\\s*(?:<div class=\"tabs\"[^>]*>.*?</div>\\s*)?<p class=\"purpose\">[^<]+</p>"));
        }
    }

    @Test
    void everyPageOfSettingsStartsWithItsTabsAndOneLineOnWhatItIsForAndEverySourceSectionToo() throws Exception {
        Pattern tabsThenPurpose = Pattern.compile("(?s)</h1>\\s*<div class=\"tabs\"[^>]*>.*?</div>\\s*<p class=\"purpose\">[^<]+</p>");
        for (String path : new String[] {"/settings/sources", "/settings/notifications", "/settings/backup", "/settings/assistant", "/settings/appearance"}) {
            assertThat(get(path).body()).as(path).containsPattern(tabsThenPurpose);
        }
        String page = get("/settings/sources").body();
        for (String section : new String[] {"bank", "after-tax", "private-expenses", "forecast"}) {
            String start = page.substring(page.indexOf("<section id=\"" + section + "\">"));
            assertThat(start).as(section).containsPattern(Pattern.compile("^<section id=\"" + section + "\">\\s*<h2>[^<]+</h2>\\s*<p class=\"purpose\">[^<]+</p>"));
        }
        assertThat(get("/settings/appearance").body()).containsPattern(Pattern.compile("(?s)<p class=\"field-hint\" id=\"theme-hint\">How the pages look\\."));
        assertThat(get("/settings/backup").body()).containsPattern(Pattern.compile("(?s)<details class=\"help\">(?:(?!</details>).)*The data folder is the only copy"));
        assertThat(get("/rules").body()).containsPattern(Pattern.compile("(?s)<details class=\"help\">(?:(?!</details>).)*The first rule that matches"));
    }

    // ----- the rule form

    @Test
    void aTooLongCounterpartyIsRefusedWithTheMessageOnTopLinkedToTheFieldAndBesideIt() throws Exception {
        long before = jdbc.sql("select count(*) from category_rule").query(Long.class).single();
        String typed = "Corner Grocery ".repeat(7).strip();

        HttpResponse<String> refused = post("/rules", rule(typed, "", ""));

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isEqualTo(before);
        String body = refused.body();
        assertThat(body).containsPattern(Pattern.compile("(?s)<p class=\"error\" role=\"alert\"><span>Counterparty: at most 100 characters\\. Nothing was saved\\.</span>\\s*<a class=\"error-link\" href=\"#counterparty\">Go to the field</a></p>"));
        assertThat(body).containsPattern(Pattern.compile("(?s)<p id=\"counterparty-error\" class=\"field-error\">.*?Counterparty: at most 100 characters\\. Nothing was saved\\."));
        assertThat(body).containsPattern(Pattern.compile("<input id=\"counterparty\"[^>]*aria-invalid=\"true\""));
        assertThat(body).containsPattern(Pattern.compile("<input id=\"counterparty\"[^>]*aria-describedby=\"counterparty-hint counterparty-error\""));
        assertThat(body).contains(typed);
        assertThat(body).containsOnlyOnce("aria-invalid=\"true\"");
    }

    @Test
    void aRuleWithNothingToRecogniseIsRefusedOnTopOnlyAndMarksNoField() throws Exception {
        HttpResponse<String> refused = post("/rules", rule("", "", ""));

        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("Fill in at least one of counterparty, IBAN or description words.").doesNotContain("aria-invalid")
                .doesNotContain("field-error\"").doesNotContain("error-link");
    }

    @Test
    void theHintsOfTheRuleFormAreSentencesUnderTheFieldsAndNoQuestionMarkIsLeft() throws Exception {
        String page = get("/rules/new").body();

        assertThat(page).containsPattern(Pattern.compile("<p class=\"field-hint\" id=\"counterparty-hint\">A part of the name is enough"));
        assertThat(page).containsPattern(Pattern.compile("<p class=\"field-hint\" id=\"words-hint\">All of these words")).doesNotContain("<span class=\"muted\"")
                .doesNotContain("class=\"help\"");
    }

    // ----- own IBANs

    @Test
    void anOwnIbanThatIsRefusedIsMarkedAtTheFieldItIsAbout() throws Exception {
        accounts.addManual("Form Current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        long before = jdbc.sql("select count(*) from own_iban").query(Long.class).single();

        HttpResponse<String> notAnIban = post("/transfers/own-ibans", Map.of("iban", "NOT AN IBAN", "name", "Old savings", "scope", "private"));
        HttpResponse<String> account = post("/transfers/own-ibans", Map.of("iban", "NL51XMPL0000000001", "name", "Old savings", "scope", "private"));
        HttpResponse<String> noName = post("/transfers/own-ibans", Map.of("iban", "NL67XMPL0000000004", "name", " ", "scope", "private"));

        assertThat(notAnIban.statusCode()).isEqualTo(200);
        assertThat(notAnIban.body()).contains("href=\"#iban\"").contains("id=\"iban-error\"").containsPattern(Pattern.compile("<input id=\"iban\"[^>]*aria-invalid=\"true\""));
        assertThat(account.body()).contains("href=\"#iban\"").contains("id=\"iban-error\"");
        assertThat(noName.body()).contains("href=\"#name\"").contains("id=\"name-error\"").containsPattern(Pattern.compile("<input id=\"name\"[^>]*aria-invalid=\"true\""))
                .doesNotContain("id=\"iban-error\"");
        assertThat(jdbc.sql("select count(*) from own_iban").query(Long.class).single()).isEqualTo(before);
    }

    // ----- categories

    @Test
    void aTakenNameInTheAddFormMarksTheNameFieldButTheSameNameInARenameShowsTheTopBoxOnly() throws Exception {
        long other = categories.categories().get(1).id();
        String taken = categories.categories().get(0).name();

        HttpResponse<String> add = post("/categories", Map.of("name", taken, "scope", ""));
        HttpResponse<String> rename = post("/categories/" + other + "/rename", Map.of("name", taken));

        assertThat(add.body()).contains("Another category already has this name").contains("href=\"#name\"").contains("id=\"name-error\"")
                .containsPattern(Pattern.compile("<input id=\"name\"[^>]*aria-invalid=\"true\""));
        assertThat(rename.body()).contains("Another category already has this name").doesNotContain("aria-invalid").doesNotContain("error-link")
                .doesNotContain("id=\"name-error\"");
    }

    @Test
    void archivingACategoryARuleUsesShowsTheTopBoxOnly() throws Exception {
        long groceries = categoryId(categories.categories().get(0).name());
        categories.addRule(new CategoryService.RuleInput("Corner Grocery", "", "", null, null, null, groceries));

        HttpResponse<String> refused = post("/categories/" + groceries + "/archive", Map.of());

        assertThat(refused.body()).contains("This category is still used").doesNotContain("aria-invalid").doesNotContain("error-link");
    }

    @Test
    void eachCategoryIsOneLineWithItsColourDotThatOpensItsChanges() throws Exception {
        long id = categories.categories().get(0).id();
        String page = get("/categories").body();

        assertThat(page).containsPattern(Pattern.compile("(?s)<li id=\"category-" + id + "\">.*?<details class=\"details category-menu fold-marker\">\\s*<summary>\\s*<span class=\"dot cat-\\d\" aria-hidden=\"true\"></span>.*?</summary>"));
        assertThat(page).contains("/categories/" + id + "/rename").contains("/categories/" + id + "/merge");
    }

    // ----- the settings page

    @Test
    void aHistoryIsFoldedWithItsCountInTheSummaryAndAnEmptyOneIsNot() throws Exception {
        long account = accounts.addManual("Run Current", Scope.PRIVATE, Kind.CURRENT, "").id();
        jdbc.sql("delete from sync_run").update();
        assertThat(get("/settings/sources").body()).contains("No sync has run yet").doesNotContain("Show 3 entries");

        for (int i = 0; i < 3; i++) {
            jdbc.sql("insert into sync_run (account_id, started_at, finished_at, trigger, outcome) values (?, ?, ?, 'user', 'ok')")
                    .params(account, "2026-10-0" + (i + 1) + "T10:00:00Z", "2026-10-0" + (i + 1) + "T10:00:05Z").update();
        }
        String page = get("/settings/sources").body();

        assertThat(page).containsPattern(Pattern.compile("(?s)<details class=\"details fold-marker\">\\s*<summary>Show 3 entries</summary>\\s*<table class=\"table runs-table\">"));
        jdbc.sql("delete from sync_run").update();
    }
}
