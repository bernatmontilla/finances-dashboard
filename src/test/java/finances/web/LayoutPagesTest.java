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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The shared layout (issue #78): navigation, footer, the order of the overview and the short age phrase. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LayoutPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final Pattern CURRENT = Pattern.compile("<a href=\"([^\"]*)\" aria-current=\"page\">([^<]*)</a>");

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-layout");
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

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static int count(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    @Test
    void theNavigationMarksTheCurrentPageOnceAndOnlyThat() throws Exception {
        String accounts = get("/accounts").body();
        assertThat(count(accounts, "aria-current=\"page\"")).isEqualTo(1);
        Matcher current = CURRENT.matcher(accounts);
        assertThat(current.find()).isTrue();
        assertThat(current.group(1)).isEqualTo("/accounts");
        assertThat(current.group(2)).isEqualTo("Accounts");
    }

    @Test
    void aFormAndTheBuildUpMarkTheSectionTheyBelongTo() throws Exception {
        // A form has no tabs (issue #723): it marks its group in the menu with "true" and has no mark of "page" at all.
        String fixed = get("/fixed-costs/new").body();
        assertThat(count(fixed, "aria-current=\"page\"")).isZero();
        assertThat(fixed).containsPattern("href=\"/budgets\" aria-current=\"true\">Plan</a>").doesNotContain("class=\"tabs\"");
        Matcher buildUp = CURRENT.matcher(get("/build-up/private").body());
        assertThat(buildUp.find()).isTrue();
        assertThat(buildUp.group(2)).isEqualTo("Today");
    }

    @Test
    void theNotFoundPageMarksNothingAndStillHasTheNavigationAndTheFooter() throws Exception {
        HttpResponse<String> page = get("/no-such-page");

        assertThat(page.statusCode()).isEqualTo(404);
        assertThat(page.body()).doesNotContain("aria-current").contains("href=\"/accounts\"").containsPattern("Version \\d+\\.\\d+\\.\\d+");
    }

    @Test
    void everyPageHasTheFooterWithTheVersion() throws Exception {
        for (String path : new String[] {"/", "/accounts", "/transactions", "/reservations", "/fixed-costs", "/settings"}) {
            String body = get(path).body();
            assertThat(body).as(path).containsPattern("<footer class=\"footer\">\\s*<p class=\"muted\">Version \\d+\\.\\d+\\.\\d+");
        }
    }

    @Test
    void theOverviewReadsHeadlinesThenWhatNeedsAttentionThenTheAccountsAndTheVersionComesLast() throws Exception {
        post("/accounts", Map.of("name", "Old Layout Account", "scope", "private", "kind", "current", "iban", "NL51XMPL0000000001"));
        Matcher id = Pattern.compile("href=\"/accounts/(\\d+)\">Old Layout Account").matcher(get("/").body());
        assertThat(id.find()).isTrue();
        post("/accounts/" + id.group(1) + "/balances", Map.of("amount", "100.00", "date", LocalDate.now().minusDays(20).toString()));

        String page = get("/").body();

        int headlines = page.indexOf("id=\"headlines\"");
        int attention = page.indexOf("id=\"attention\"");
        int accounts = page.indexOf(">Accounts</h2>");
        int row = page.indexOf(">Old Layout Account</a>", accounts);
        assertThat(headlines).isPositive();
        assertThat(attention).isGreaterThan(headlines);
        assertThat(accounts).isGreaterThan(attention);
        assertThat(row).isGreaterThan(accounts);
        assertThat(page.indexOf("Version ")).isGreaterThan(row);
        assertThat(page).doesNotContain(">Overview</h2>");
    }

    @Test
    void anAgeIsASmallBadgeAndItsDateAndLongPhraseOpenOnTapOrHover() throws Exception {
        post("/accounts", Map.of("name", "Phrase Account", "scope", "private", "kind", "current", "iban", "NL24XMPL0000000002"));
        Matcher id = Pattern.compile("href=\"/accounts/(\\d+)\">Phrase Account").matcher(get("/").body());
        assertThat(id.find()).isTrue();
        String today = LocalDate.now().toString();
        post("/accounts/" + id.group(1) + "/balances", Map.of("amount", "250.00", "date", today));

        String page = get("/").body();
        String longToday = DateText.longDate(LocalDate.now());
        Pattern age = Pattern.compile("<details data-badge=\"age\"\\s+class=\"age muted\"\\s+title=\"as of " + longToday + "\">\\s*<summary>today</summary>\\s*<span>\\(today\\)</span>\\s*<span>as of "
                + longToday + "</span>");

        assertThat(page).as("the age as a badge with the long phrase and the date inside").containsPattern(age);
    }

    // ----- the grouped menu (issue #303)

    private static final Pattern HREF = Pattern.compile("<a [^>]*?href=\"([^\"]*)\"");

    private static String nav(String page) {
        int start = page.indexOf("<nav");
        return page.substring(start, page.indexOf("</nav>", start));
    }

    @Test
    void theMenuListsEveryEntryInOrderWithTheSkipLinkFirst() throws Exception {
        List<String> hrefs = new ArrayList<>();
        Matcher found = HREF.matcher(nav(get("/").body()));
        while (found.find()) {
            hrefs.add(found.group(1));
        }

        assertThat(hrefs).containsExactly("#content", "#content", "/", "/review", "/transactions", "/budgets", "/wealth", "/wealth", "/accounts", "/goals", "/runway",
                "/monthly-review", "/monthly-review", "/yearly-review", "/settings", "/categories", "/categories#inbox-start", "/history-cleanup", "/transfers/own-ibans",
                "/settings#bank", "/settings#after-tax", "/settings#notifications", "/settings#backup", "#menu");
        assertThat(nav(get("/").body())).doesNotContain("menu-plan");
        assertThat(get("/").body()).contains("<main id=\"content\">").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void theSettingsSectionsAreAGroupOfTheMenuAndOnlyTheSettingsLinkIsMarkedOnTheSettingsPages() throws Exception {
        String menu = nav(get("/").body());

        int group = menu.indexOf("class=\"menu-sheet menu-group menu-settings\"");
        assertThat(group).as("Settings is a group of the menu").isPositive();
        String settings = menu.substring(group);
        assertThat(settings).containsSubsequence(">Settings</a>", ">Categories and rules<", ">Inbox start date<", ">History clean-up<", ">Transfers and own IBANs<", ">Bank links<",
                ">Sources<", ">Notifications<", ">Backup and export<");
        assertThat(count(settings, "<ul>")).as("one list of sections").isEqualTo(1);
        // Every section the menu names exists, and every page of a section marks Settings (one aria-current="page" only).
        String page = get("/settings").body();
        for (String id : new String[] {"bank", "after-tax", "notifications", "backup"}) {
            assertThat(page).contains("id=\"" + id + "\"");
        }
        assertThat(count(page, "aria-current=\"page\"")).isEqualTo(1);
        assertThat(page).containsPattern("href=\"/settings\" aria-current=\"page\">Settings</a>");
    }

    @Test
    void thePageAndItsGroupAreMarked() throws Exception {
        String accounts = get("/accounts").body();
        assertThat(count(accounts, "aria-current=\"page\"")).isEqualTo(1);
        assertThat(accounts).containsPattern("href=\"/wealth\" aria-current=\"true\">Wealth</a>").doesNotContainPattern("aria-current=\"true\"[^>]*>Reports<");
        // On a phone the pages of Wealth, Reports and Settings sit behind More, so More is marked too.
        assertThat(accounts).containsPattern("href=\"#menu\" aria-current=\"true\">More</a>");
        assertThat(get("/settings").body()).containsPattern("href=\"#menu\" aria-current=\"true\">More</a>");
        assertThat(get("/budgets").body()).containsPattern("href=\"#menu\">More</a>");
        String fixed = get("/fixed-costs/new").body();
        assertThat(fixed).containsPattern("aria-current=\"true\">Plan</a>").doesNotContain("aria-current=\"page\"");
        String advances = get("/advances").body();
        assertThat(count(advances, "aria-current=\"page\"")).isEqualTo(1);
        assertThat(advances).containsPattern("aria-current=\"true\">Plan</a>").containsPattern("aria-current=\"page\">Advances</a>");
        String buildUp = get("/build-up/private").body();
        assertThat(buildUp).doesNotContain("aria-current=\"true\"");
        assertThat(get("/review").body()).containsPattern("href=\"/review\" aria-current=\"page\">");
        assertThat(get("/runway").body()).containsPattern("aria-current=\"page\">Runway</a>").containsPattern("aria-current=\"true\">Wealth</a>");
        // Every page of Settings marks Settings (they all pass `settings`; the Settings page itself and its sections alike).
        for (String path : new String[] {"/settings", "/categories", "/rules", "/history-cleanup", "/transfers/own-ibans", "/transfers/proposals"}) {
            Matcher current = CURRENT.matcher(get(path).body());
            assertThat(current.find()).as(path).isTrue();
            assertThat(current.group(2)).as(path).isEqualTo("Settings");
        }
        assertThat(get("/no-such-page").body()).doesNotContain("aria-current");
    }

    @Test
    void everyListPageOfAGroupHasItsTabsWithItsOwnTabMarked() throws Exception {
        Map<String, List<String>> groups = Map.of(
                "Pages of Plan", List.of("/budgets", "/fixed-costs", "/reservations", "/income", "/advances", "/forecast"),
                "Pages of Wealth", List.of("/wealth", "/accounts", "/goals", "/runway"),
                "Pages of Reports", List.of("/monthly-review", "/yearly-review"));
        Map<String, List<String>> tabNames = Map.of(
                "Pages of Plan", List.of("Budgets", "Fixed costs", "Reserved", "Income", "Advances", "Forecast"),
                "Pages of Wealth", List.of("Net worth", "Accounts", "Savings goals", "Runway"),
                "Pages of Reports", List.of("Monthly review", "Yearly review"));
        for (Map.Entry<String, List<String>> group : groups.entrySet()) {
            for (String path : group.getValue()) {
                String page = get(path).body();
                assertThat(count(page, "class=\"tabs\"")).as(path).isEqualTo(1);
                int start = page.indexOf("<div class=\"tabs\"");
                String tabs = page.substring(start, page.indexOf("</div>", start));
                assertThat(tabs).as(path).contains("role=\"navigation\"").contains("aria-label=\"" + group.getKey() + "\"");
                List<String> hrefs = new ArrayList<>();
                Matcher found = HREF.matcher(tabs);
                while (found.find()) {
                    hrefs.add(found.group(1));
                }
                assertThat(hrefs).as(path).containsExactlyElementsOf(group.getValue());
                List<String> names = new ArrayList<>();
                Matcher link = Pattern.compile("<a [^>]*>([^<]*)</a>").matcher(tabs);
                while (link.find()) {
                    names.add(link.group(1));
                }
                assertThat(names).as(path).containsExactlyElementsOf(tabNames.get(group.getKey()));
                assertThat(count(tabs, "aria-current=\"page\"")).as(path).isEqualTo(1);
                assertThat(tabs).as(path).containsPattern("href=\"" + Pattern.quote(path) + "\" aria-current=\"page\">");
                assertThat(count(page, "aria-current=\"page\"")).as(path + " has one mark of page").isEqualTo(1);
            }
        }
    }

    @Test
    void theMenuNamesTheOldPagesByTheirNewNames() throws Exception {
        String menu = nav(get("/").body());
        assertThat(menu).containsSubsequence(">Today<", ">To do<", ">Transactions<", ">Plan<", ">Wealth<", ">Reports<", ">Settings<", ">More<");
        assertThat(menu).doesNotContain(">Home<").doesNotContain(">Inbox<");
        assertThat(get("/reservations").body()).contains("<h1>Reserved</h1>").contains("<title>Reserved");
    }

    @Test
    void settingsStartsWithLinksToItsSections() throws Exception {
        String page = get("/settings").body();
        int hub = page.indexOf("class=\"hub\"");
        assertThat(hub).isPositive();
        String list = page.substring(hub, page.indexOf("</ul>", hub));
        for (String href : new String[] {"/categories", "/rules", "/categories#inbox-start", "/history-cleanup", "/transfers/proposals", "/transfers/own-ibans", "#bank", "#after-tax", "#private-expenses",
                "#backup"}) {
            assertThat(list).contains("href=\"" + href + "\"");
        }
        for (String id : new String[] {"bank", "after-tax", "private-expenses", "backup"}) {
            assertThat(page).contains("id=\"" + id + "\"");
        }
    }

    @Test
    void aFormGetsTheNarrowWidthAndAListDoesNot() throws Exception {
        assertThat(get("/fixed-costs/new").body()).contains("<main id=\"content\" class=\"narrow\">");
        assertThat(get("/transactions").body()).contains("<main id=\"content\">");
        assertThat(get("/").body()).contains("<main id=\"content\">");
    }
}
