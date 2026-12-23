package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.settings.OptionalPages;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The saving and budget pages that are linked only once they are used or switched on (issue #846), through the real application on a temporary data folder:
 * the menu, the tabs, Today and Settings. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OptionalPagesPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-optional-pages");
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
    OptionalPages pages;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void nothingInUse() {
        pages.choose(OptionalPages.Choice.USED);
        jdbc.sql("delete from budget").update();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> save(String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/pages"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static List<String> links(String html) {
        List<String> found = new ArrayList<>();
        Matcher link = Pattern.compile("<a [^>]*?href=\"([^\"]*)\"").matcher(html);
        while (link.find()) {
            found.add(link.group(1));
        }
        return found;
    }

    private static String menu(String page) {
        return page.substring(page.indexOf("<nav"), page.indexOf("</nav>"));
    }

    private static String tabs(String page) {
        int start = page.indexOf("<div class=\"tabs\"");
        return page.substring(start, page.indexOf("</div>", start));
    }

    private void budget() {
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (1, '2026-06', 40000, 'EUR', '2026-06-01T10:00:00Z')").update();
    }

    @Test
    void whatIsNotInUseHasNoLinkInTheMenuTheTabsOrTodayAndPlanOpensFixedCosts() throws Exception {
        String today = get("/").body();
        assertThat(links(menu(today))).doesNotContain("/budgets", "/goals", "/runway").contains("/fixed-costs", "/wealth", "/accounts");
        assertThat(menu(today)).contains("href=\"/fixed-costs\">Plan</a>");
        assertThat(today).doesNotContain("id=\"budgets-card\"").doesNotContain("id=\"runway-line\"").doesNotContain("class=\"today-stack\"");
        assertThat(links(tabs(get("/fixed-costs").body()))).containsExactly("/fixed-costs", "/income", "/forecast");
        assertThat(links(tabs(get("/wealth").body()))).containsExactly("/wealth", "/accounts");
    }

    @Test
    void aHiddenPageStillOpensAndThenHasItsOwnTabSoThatItIsClearWhereYouAre() throws Exception {
        for (String path : new String[] {"/budgets", "/reservations", "/advances", "/goals", "/runway"}) {
            HttpResponse<String> page = get(path);
            assertThat(page.statusCode()).as(path).isEqualTo(200);
            assertThat(tabs(page.body())).as(path).contains("href=\"" + path + "\" aria-current=\"page\"");
        }
        assertThat(links(tabs(get("/budgets").body()))).as("only its own").containsExactly("/budgets", "/fixed-costs", "/income", "/forecast");
    }

    @Test
    void theFirstBudgetPutsBudgetsInTheMenuAndOnTodayAndNothingElse() throws Exception {
        budget();

        String today = get("/").body();
        assertThat(menu(today)).contains("href=\"/budgets\">Plan</a>");
        assertThat(today).contains("id=\"budgets-card\"");
        assertThat(links(menu(today))).doesNotContain("/goals", "/runway");
        assertThat(links(tabs(get("/fixed-costs").body()))).containsExactly("/budgets", "/fixed-costs", "/income", "/forecast");
    }

    @Test
    void settingsSwitchesThemAllOnAndListsWhatIsHiddenWithALinkToStart() throws Exception {
        String before = get("/settings/appearance").body();
        assertThat(before).contains("<legend>Saving and budget pages</legend>").contains("value=\"used\" checked=\"checked\"").contains("Not in the menu now.");
        String section = before.substring(before.indexOf("<section id=\"pages\">"));
        assertThat(links(section)).startsWith("/budgets", "/reservations", "/advances", "/goals", "/runway");

        HttpResponse<String> saved = save("pages=all");
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/appearance?pages=saved");
        String after = get("/settings/appearance?pages=saved").body();
        assertThat(after).contains("Pages saved.").contains("value=\"all\" checked=\"checked\"").doesNotContain("Not in the menu now.");
        assertThat(links(tabs(get("/fixed-costs").body()))).containsExactly("/budgets", "/fixed-costs", "/reservations", "/income", "/advances", "/forecast");
        assertThat(links(tabs(get("/wealth").body()))).containsExactly("/wealth", "/accounts", "/goals", "/runway");
        assertThat(get("/").body()).contains("id=\"budgets-card\"");
    }

    @Test
    void aMissingOrUnknownChoiceAnswers400AndStoresNothing() throws Exception {
        pages.choose(OptionalPages.Choice.ALL);
        for (String body : new String[] {"", "pages=", "pages=some"}) {
            HttpResponse<String> refused = save(body);
            assertThat(refused.statusCode()).as(body).isEqualTo(400);
            assertThat(refused.body()).contains("Choose which pages to show.");
        }
        assertThat(pages.choice()).isEqualTo(OptionalPages.Choice.ALL);
    }
}
