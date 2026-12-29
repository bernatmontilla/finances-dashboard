package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The tabs of a group (issue #723): the twelve list pages of Plan, Wealth and Reports each include {@code fragments :: groupTabs(} once, and no other template
 * does (a form or a detail page only marks its group in the menu). The tabs fragment is the second navigation landmark, so the page shell stays at one
 * {@code <nav>}; the check reads the templates, so a new page of a group cannot be forgotten.
 */
class NavigationGuardTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    static final Set<String> GROUP_LIST_PAGES = Set.of("budgets.html", "fixed-costs.html", "reservations.html", "income.html", "advances.html", "forecast.html",
            "wealth.html", "accounts.html", "goals.html", "runway.html", "monthly-review.html", "yearly-review.html");

    private static final String TABS = "fragments :: groupTabs(";

    /** What is wrong with the use of the tabs in one template, as readable lines. */
    static List<String> problems(String name, String html) {
        List<String> found = new ArrayList<>();
        String code = html.replaceAll("(?s)<!--.*?-->", "");
        int uses = code.split(java.util.regex.Pattern.quote(TABS), -1).length - 1;
        if (name.equals("fragments.html")) {
            return found;
        }
        if (GROUP_LIST_PAGES.contains(name) && uses != 1) {
            found.add(name + ": a list page of a group must include " + TABS + " exactly once, has " + uses);
        }
        if (!GROUP_LIST_PAGES.contains(name) && uses != 0) {
            found.add(name + ": only the list pages of a group have its tabs (a form or a detail page marks its group in the menu only)");
        }
        return found;
    }

    @Test
    void everyListPageOfAGroupHasItsTabsAndNoOtherPageDoes() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).sorted().toList()) {
                found.addAll(problems(file.getFileName().toString(), Files.readString(file)));
            }
        }
        for (String name : GROUP_LIST_PAGES) {
            assertThat(TEMPLATES.resolve(name)).as(name + " exists").exists();
        }
        assertThat(found).as("tabs of a group (issue #723)").isEmpty();
    }

    @Test
    void theTabsFragmentIsOneRoleNavigationWithItsOwnName() throws IOException {
        String html = Files.readString(TEMPLATES.resolve("fragments.html")).replaceAll("(?s)<!--.*?-->", "");
        int at = html.indexOf("th:fragment=\"groupTabs(");
        assertThat(at).as("fragments.html has the groupTabs fragment").isPositive();
        String tag = html.substring(html.lastIndexOf('<', at), html.indexOf("</th:block>", at));
        assertThat(tag).contains("role=\"navigation\"").contains("th:aria-label=");
        assertThat(tag).as("the tabs are not a nav element (a page has exactly one)").doesNotStartWith("<nav");
    }

    @Test
    void aMissingDoubledOrStrayUseIsFoundAndNamed() {
        assertThat(problems("budgets.html", "<main><div th:replace=\"~{fragments :: groupTabs('budgets')}\"></div></main>")).isEmpty();
        assertThat(problems("budgets.html", "<main></main>")).singleElement().asString().contains("budgets.html").contains("exactly once");
        assertThat(problems("goals.html", "<div th:replace=\"~{fragments :: groupTabs('goals')}\"></div><div th:replace=\"~{fragments :: groupTabs('goals')}\"></div>")).hasSize(1);
        assertThat(problems("fixed-cost-form.html", "<div th:replace=\"~{fragments :: groupTabs('fixedCosts')}\"></div>")).singleElement().asString().contains("only the list pages");
        assertThat(problems("fixed-cost-form.html", "<main></main>")).isEmpty();
        assertThat(problems("income.html", "<!-- fragments :: groupTabs( in a comment --><div th:replace=\"~{fragments :: groupTabs('income')}\"></div>")).isEmpty();
    }

    // ----- the tabs of To do (issue #725): the three templates of its pages include `todoTabs` once, no other template does

    static final Set<String> TODO_PAGES = Set.of("review.html", "review-one.html", "review-tab.html");

    private static final String TODO_TABS = "fragments :: todoTabs(";

    static List<String> todoProblems(String name, String html) {
        List<String> found = new ArrayList<>();
        if (name.equals("fragments.html")) {
            return found;
        }
        String code = html.replaceAll("(?s)<!--.*?-->", "");
        int uses = code.split(java.util.regex.Pattern.quote(TODO_TABS), -1).length - 1;
        if (TODO_PAGES.contains(name) && uses != 1) {
            found.add(name + ": a page of To do must include " + TODO_TABS + " exactly once, has " + uses);
        }
        if (!TODO_PAGES.contains(name) && uses != 0) {
            found.add(name + ": only the pages of To do have its tabs");
        }
        return found;
    }

    @Test
    void thePagesOfToDoHaveTheirTabsOnceAndNoOtherPageDoes() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).sorted().toList()) {
                found.addAll(todoProblems(file.getFileName().toString(), Files.readString(file)));
            }
        }
        for (String name : TODO_PAGES) {
            assertThat(TEMPLATES.resolve(name)).as(name + " exists").exists();
        }
        assertThat(found).as("tabs of To do (issue #725)").isEmpty();
    }

    @Test
    void theToDoTabsFragmentIsOneRoleNavigationWithItsOwnNameAndNotANavElement() throws IOException {
        String html = Files.readString(TEMPLATES.resolve("fragments.html")).replaceAll("(?s)<!--.*?-->", "");
        int at = html.indexOf("th:fragment=\"todoTabs(");
        assertThat(at).as("fragments.html has the todoTabs fragment").isPositive();
        String tag = html.substring(html.lastIndexOf('<', at), html.indexOf("</div>", at));
        assertThat(tag).contains("role=\"navigation\"").contains("th:aria-label=");
        assertThat(tag).doesNotStartWith("<nav");
    }

    @Test
    void aMissingDoubledOrStrayUseOfTheToDoTabsIsFound() {
        assertThat(todoProblems("review.html", "<div th:replace=\"~{fragments :: todoTabs('categorise', ${tabs})}\"></div>")).isEmpty();
        assertThat(todoProblems("review-one.html", "<main></main>")).singleElement().asString().contains("exactly once");
        assertThat(todoProblems("review-tab.html", "<div th:replace=\"~{fragments :: todoTabs('a', ${t})}\"></div><div th:replace=\"~{fragments :: todoTabs('a', ${t})}\"></div>")).hasSize(1);
        assertThat(todoProblems("budgets.html", "<div th:replace=\"~{fragments :: todoTabs('a', ${t})}\"></div>")).singleElement().asString().contains("only the pages of To do");
    }

    // ----- the tabs of Settings (issue #730): the eight pages that are a tab include `settingsTabs` once, no other template does

    static final Set<String> SETTINGS_PAGES = Set.of("categories.html", "rules.html", "history-cleanup.html", "own-ibans.html",
            "settings-sources.html", "settings-notifications.html", "settings-backup.html", "settings-assistant.html", "settings-appearance.html");

    private static final String SETTINGS_TABS = "fragments :: settingsTabs(";

    static List<String> settingsProblems(String name, String html) {
        List<String> found = new ArrayList<>();
        if (name.equals("fragments.html")) {
            return found;
        }
        String code = html.replaceAll("(?s)<!--.*?-->", "");
        int uses = code.split(java.util.regex.Pattern.quote(SETTINGS_TABS), -1).length - 1;
        if (SETTINGS_PAGES.contains(name) && uses != 1) {
            found.add(name + ": a page of Settings must include " + SETTINGS_TABS + " exactly once, has " + uses);
        }
        if (!SETTINGS_PAGES.contains(name) && uses != 0) {
            found.add(name + ": only the pages of Settings have its tabs");
        }
        return found;
    }

    @Test
    void thePagesOfSettingsHaveTheirTabsOnceAndNoOtherPageDoes() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).sorted().toList()) {
                found.addAll(settingsProblems(file.getFileName().toString(), Files.readString(file)));
            }
        }
        for (String name : SETTINGS_PAGES) {
            assertThat(TEMPLATES.resolve(name)).as(name + " exists").exists();
        }
        assertThat(found).as("tabs of Settings (issue #730)").isEmpty();
    }

    @Test
    void theSettingsTabsFragmentIsOneRoleNavigationWithItsOwnNameAndNotANavElement() throws IOException {
        String html = Files.readString(TEMPLATES.resolve("fragments.html")).replaceAll("(?s)<!--.*?-->", "");
        int at = html.indexOf("th:fragment=\"settingsTabs(");
        assertThat(at).as("fragments.html has the settingsTabs fragment").isPositive();
        String tag = html.substring(html.lastIndexOf('<', at), html.indexOf("</div>", at));
        assertThat(tag).contains("role=\"navigation\"").contains("th:aria-label=");
        assertThat(tag).doesNotStartWith("<nav");
    }

    @Test
    void aMissingDoubledOrStrayUseOfTheSettingsTabsIsFound() {
        assertThat(settingsProblems("categories.html", "<div th:replace=\"~{fragments :: settingsTabs('categories')}\"></div>")).isEmpty();
        assertThat(settingsProblems("settings-backup.html", "<main></main>")).singleElement().asString().contains("exactly once");
        assertThat(settingsProblems("rules.html", "<div th:replace=\"~{fragments :: settingsTabs('categories')}\"></div><div th:replace=\"~{fragments :: settingsTabs('categories')}\"></div>")).hasSize(1);
        assertThat(settingsProblems("rule-form.html", "<div th:replace=\"~{fragments :: settingsTabs('categories')}\"></div>")).singleElement().asString().contains("only the pages of Settings");
    }

    // ----- the tabs of one account (issue #755): the four templates of its pages include `accountTabs` once, no other template does

    static final Set<String> ACCOUNT_PAGES = Set.of("account.html", "account-transactions.html", "account-balances.html", "account-setup.html");

    private static final String ACCOUNT_TABS = "fragments :: accountTabs(";

    static List<String> accountProblems(String name, String html) {
        List<String> found = new ArrayList<>();
        if (name.equals("fragments.html")) {
            return found;
        }
        String code = html.replaceAll("(?s)<!--.*?-->", "");
        int uses = code.split(java.util.regex.Pattern.quote(ACCOUNT_TABS), -1).length - 1;
        if (ACCOUNT_PAGES.contains(name) && uses != 1) {
            found.add(name + ": a page of an account must include " + ACCOUNT_TABS + " exactly once, has " + uses);
        }
        if (!ACCOUNT_PAGES.contains(name) && uses != 0) {
            found.add(name + ": only the four pages of an account have its tabs");
        }
        return found;
    }

    @Test
    void theFourPagesOfAnAccountHaveItsTabsOnceAndNoOtherPageDoes() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).sorted().toList()) {
                found.addAll(accountProblems(file.getFileName().toString(), Files.readString(file)));
            }
        }
        for (String name : ACCOUNT_PAGES) {
            assertThat(TEMPLATES.resolve(name)).as(name + " exists").exists();
        }
        assertThat(found).as("tabs of an account (issue #755)").isEmpty();
    }

    @Test
    void theAccountTabsFragmentIsOneRoleNavigationWithItsOwnNameAndNotANavElement() throws IOException {
        String html = Files.readString(TEMPLATES.resolve("fragments.html")).replaceAll("(?s)<!--.*?-->", "");
        int at = html.indexOf("th:fragment=\"accountTabs(");
        assertThat(at).as("fragments.html has the accountTabs fragment").isPositive();
        String tag = html.substring(html.lastIndexOf('<', at), html.indexOf("</div>", at));
        assertThat(tag).contains("role=\"navigation\"").contains("th:aria-label=");
        assertThat(tag).doesNotStartWith("<nav");
    }

    @Test
    void aMissingDoubledOrStrayUseOfTheAccountTabsIsFound() {
        assertThat(accountProblems("account.html", "<div th:replace=\"~{fragments :: accountTabs(${account}, 'overview')}\"></div>")).isEmpty();
        assertThat(accountProblems("account-setup.html", "<main></main>")).singleElement().asString().contains("exactly once");
        assertThat(accountProblems("account-balances.html", "<div th:replace=\"~{fragments :: accountTabs(${account}, 'balances')}\"></div><div th:replace=\"~{fragments :: accountTabs(${account}, 'balances')}\"></div>")).hasSize(1);
        assertThat(accountProblems("account-form.html", "<div th:replace=\"~{fragments :: accountTabs(${account}, 'setup')}\"></div>")).singleElement().asString().contains("only the four pages");
        assertThat(accountProblems("account-form.html", "<main></main>")).isEmpty();
    }

    /** Settings is no page of its own any more (issue #730): a link or a click path to {@code /settings#section} would land on the first tab, so none is written in the code. */
    @Test
    void noCodeOrTemplateLinksToASectionOfTheOldSettingsPage() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            for (Path file : files.filter(Files::isRegularFile).filter(f -> !f.toString().endsWith(".png") && !f.toString().endsWith(".ico")).toList()) {
                String text = Files.readString(file);
                int at = text.indexOf("/settings#");
                if (at >= 0) {
                    found.add(file + ": " + text.substring(Math.max(0, at - 20), Math.min(text.length(), at + 30)).replace('\n', ' '));
                }
            }
        }
        assertThat(found).as("links to /settings#section; name the page that holds it (/settings/sources#bank, /settings/notifications, ...)").isEmpty();
    }
}
