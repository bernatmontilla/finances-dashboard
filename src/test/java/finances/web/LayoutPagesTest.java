package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.settings.OptionalPages;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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

    @Autowired
    OptionalPages optionalPages;

    /** These tests are about the whole menu; what is hidden until it is used is in {@link OptionalPagesPagesTest}. */
    @BeforeEach
    void everyPageIsInTheMenu() {
        optionalPages.choose(OptionalPages.Choice.ALL);
    }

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
        for (String path : new String[] {"/", "/accounts", "/transactions", "/reservations", "/fixed-costs", "/settings/sources"}) {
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
        Pattern age = Pattern.compile("<details data-badge=\"age\"\\s+class=\"age muted\"\\s+title=\"as of " + longToday + "\">\\s*<summary>today<span class=\"visually-hidden\">: Phrase Account</span></summary>\\s*<span>\\(today\\)</span>\\s*<span>as of "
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
                "/monthly-review", "/monthly-review", "/yearly-review", "/settings", "/categories", "/transfers/own-ibans", "/settings/sources", "/settings/notifications",
                "/settings/backup", "/settings/assistant", "/settings/appearance", "#menu");
        assertThat(nav(get("/").body())).doesNotContain("menu-plan");
        assertThat(get("/").body()).contains("<main id=\"content\">").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void theSettingsTabsAreAGroupOfTheMenuAndEverySettingsPageMarksSettingsWithTheTrueMarkAndItsTabWithPage() throws Exception {
        String menu = nav(get("/").body());

        int group = menu.indexOf("class=\"menu-sheet menu-group menu-settings\"");
        assertThat(group).as("Settings is a group of the menu").isPositive();
        String settings = menu.substring(group);
        assertThat(settings).containsSubsequence(">Settings</a>", ">Categories and rules<", ">Transfers and own IBANs<", ">Bank and sources<", ">Notifications<",
                ">Backup and export<", ">AI assistant<", ">Appearance<");
        assertThat(count(settings, "<ul>")).as("one list of sections").isEqualTo(1);
        // Every tab the menu names is a page that marks Settings with "true" and itself, as the tab, with the one "page" (issue #730).
        String[][] tabs = {{"/categories", "Categories and rules"}, {"/transfers/own-ibans", "Transfers and own IBANs"}, {"/settings/sources", "Bank and sources"},
                {"/settings/notifications", "Notifications"}, {"/settings/backup", "Backup and export"}, {"/settings/assistant", "AI assistant"}, {"/settings/appearance", "Appearance"}};
        for (String[] tab : tabs) {
            String page = get(tab[0]).body();
            assertThat(count(page, "aria-current=\"page\"")).as(tab[0]).isEqualTo(1);
            assertThat(page).as(tab[0]).containsPattern("href=\"/settings\" aria-current=\"true\">Settings</a>")
                    .containsPattern("href=\"" + tab[0] + "\" aria-current=\"page\">" + tab[1] + "</a>");
        }
        for (String id : new String[] {"bank", "after-tax", "private-expenses", "business-fixed-costs", "forecast"}) {
            assertThat(get("/settings/sources").body()).contains("id=\"" + id + "\"");
        }
        assertThat(get("/settings/notifications").body()).contains("id=\"notifications\"");
        assertThat(get("/settings/backup").body()).contains("id=\"backup\"");
    }

    @Test
    void thePageAndItsGroupAreMarked() throws Exception {
        String accounts = get("/accounts").body();
        assertThat(count(accounts, "aria-current=\"page\"")).isEqualTo(1);
        assertThat(accounts).containsPattern("href=\"/wealth\" aria-current=\"true\">Wealth</a>").doesNotContainPattern("aria-current=\"true\"[^>]*>Reports<");
        // On a phone the pages of Wealth, Reports and Settings sit behind More, so More is marked too.
        assertThat(accounts).containsPattern("href=\"#menu\" aria-current=\"true\">More</a>");
        assertThat(get("/settings/sources").body()).containsPattern("href=\"#menu\" aria-current=\"true\">More</a>");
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
        // Every page of Settings marks Settings with "true" (they all pass `settings`); the pages that are a tab carry the one "page" on the tab, the others none (issue #730).
        for (String path : new String[] {"/categories", "/rules", "/history-cleanup", "/transfers/own-ibans", "/settings/sources", "/settings/notifications", "/settings/backup",
                "/settings/appearance", "/transfers/proposals", "/settings/bank/link"}) {
            String page = get(path).body();
            assertThat(page).as(path).containsPattern("href=\"/settings\" aria-current=\"true\">Settings</a>");
            assertThat(count(page, "aria-current=\"page\"")).as(path).isLessThanOrEqualTo(1);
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
    void everyPageNamesTheIconOfTheAppAndEachIsServedFromTheApp() throws Exception {
        String head = get("/").body().split("</head>")[0];
        assertThat(head).contains("rel=\"icon\" type=\"image/png\" sizes=\"192x192\" href=\"/icon-192.png\"").contains("rel=\"apple-touch-icon\" href=\"/apple-touch-icon.png\"")
                .contains("rel=\"manifest\" href=\"/manifest.json\"");
        Map<String, String> served = Map.of("/icon-192.png", "image/png", "/icon-512.png", "image/png", "/apple-touch-icon.png", "image/png",
                "/manifest.json", "application/json");
        for (Map.Entry<String, String> file : served.entrySet()) {
            HttpResponse<String> answer = get(file.getKey());
            assertThat(answer.statusCode()).as(file.getKey()).isEqualTo(200);
            assertThat(answer.headers().firstValue("Content-Type").orElse("")).as(file.getKey()).startsWith(file.getValue());
        }
        Matcher icons = Pattern.compile("\"src\": \"([^\"]+)\"").matcher(get("/manifest.json").body());
        while (icons.find()) {
            assertThat(served).as("an icon the manifest names").containsKey(icons.group(1));
        }
    }

    @Test
    void settingsOpensAShortMenuOfItsPagesAndTheTabsAreOneRowOfSevenOnEveryPageThatIsATab() throws Exception {
        HttpResponse<String> settings = get("/settings");
        assertThat(settings.statusCode()).as("a page of its own again: the menu, not the first tab").isEqualTo(200);
        String menu = settings.body().substring(settings.body().indexOf("<ul class=\"settings-menu"), settings.body().indexOf("</ul>", settings.body().indexOf("<ul class=\"settings-menu")));
        assertThat(menu).containsSubsequence("href=\"/categories\"", "href=\"/transfers/own-ibans\"", "href=\"/settings/sources\"", "href=\"/settings/notifications\"",
                "href=\"/settings/backup\"", "href=\"/settings/assistant\"", "href=\"/settings/appearance\"");
        assertThat(count(menu, "class=\"muted\"")).as("one line about each").isEqualTo(7);
        assertThat(settings.body()).containsPattern("href=\"/settings\" aria-current=\"true\">Settings</a>");
        String page = get("/categories").body();
        assertThat(page).contains("aria-label=\"Pages of Settings\"").containsPattern("aria-current=\"page\">Categories and rules</a>");
        int tabs = page.indexOf("aria-label=\"Pages of Settings\"");
        String row = page.substring(tabs, page.indexOf("</div>", tabs));
        for (String href : new String[] {"/categories", "/transfers/own-ibans", "/settings/sources", "/settings/notifications", "/settings/backup", "/settings/assistant", "/settings/appearance"}) {
            assertThat(row).contains("href=\"" + href + "\"");
        }
        // The map of the old sections: the script sends an old /settings#section link to the page that holds the section now.
        assertThat(menu).contains("data-moved-bank=\"/settings/sources#bank\"").contains("data-moved-after-tax=\"/settings/sources#after-tax\"")
                .contains("data-moved-private-expenses=\"/settings/sources#private-expenses\"").contains("data-moved-business-fixed-costs=\"/settings/sources#business-fixed-costs\"")
                .contains("data-moved-forecast=\"/settings/sources#forecast\"").contains("data-moved-notifications=\"/settings/notifications\"")
                .contains("data-moved-backup=\"/settings/backup\"").contains("data-moved-theme=\"/settings/appearance\"");
        for (String path : new String[] {"/rules", "/history-cleanup", "/transfers/own-ibans", "/settings/sources", "/settings/notifications", "/settings/backup", "/settings/assistant", "/settings/appearance"}) {
            String other = get(path).body();
            assertThat(count(other, "aria-label=\"Pages of Settings\"")).as(path).isEqualTo(1);
            assertThat(other).as(path).containsPattern("<h1>[^<]+</h1>");
            if (!path.equals("/history-cleanup")) {
                assertThat(other).as(path).contains("class=\"purpose\"");
            }
        }
        for (String path : new String[] {"/transfers/proposals", "/settings/bank/link", "/rules/new"}) {
            assertThat(get(path).body()).as(path).doesNotContain("Pages of Settings");
        }
    }

    @Test
    void aFormGetsTheNarrowWidthAndAListDoesNot() throws Exception {
        assertThat(get("/fixed-costs/new").body()).contains("<main id=\"content\" class=\"narrow\">");
        assertThat(get("/transactions").body()).contains("<main id=\"content\">");
        assertThat(get("/").body()).contains("<main id=\"content\">");
    }
}
