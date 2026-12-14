package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * What a read of the templates can check for accessibility (issue #317): every field has a label, and every page sits in the one shell (a header
 * with the skip link and the menu before {@code main}, the footer after it). What needs a person (colour alone, tap targets, focus, keyboard order)
 * is walked by hand in the demo; the rendered structure is checked by {@code DemoDataTest}. A handler attribute ({@code on…=}) is refused by
 * {@code GuardTest.scriptProblems}, not again here.
 */
class AccessibilityGuardTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");
    private static final Pattern TAG = Pattern.compile("(?is)<(/?)(label|input|select|textarea)\\b([^>]*)>");

    private static String attribute(String attrs, String name) {
        Matcher m = Pattern.compile("(?is)(?:^|\\s)(?:th:)?" + name + "=\"([^\"]*)\"").matcher(attrs);
        return m.find() ? m.group(1) : null;
    }

    private static boolean has(String attrs, String name) {
        return Pattern.compile("(?is)(?:^|\\s)(?:th:)?" + name + "(=|\\s|$)").matcher(attrs).find();
    }

    /** The fields of one template (its text) that no label, aria-label or aria-labelledby names, as readable lines. */
    static List<String> unlabelled(String name, String html) {
        String text = html.replaceAll("(?s)<!--.*?-->", "");
        Set<String> labelled = new HashSet<>();
        Matcher m = TAG.matcher(text);
        while (m.find()) {
            if (m.group(1).isEmpty() && m.group(2).equalsIgnoreCase("label")) {
                String target = attribute(m.group(3), "for");
                if (target != null) {
                    labelled.add(target);
                }
            }
        }
        List<String> found = new ArrayList<>();
        int inLabel = 0;
        m = TAG.matcher(text);
        while (m.find()) {
            boolean closing = !m.group(1).isEmpty();
            String tag = m.group(2).toLowerCase();
            String attrs = m.group(3);
            if (tag.equals("label")) {
                inLabel += closing ? -1 : 1;
                continue;
            }
            if (closing || !needsALabel(tag, attrs)) {
                continue;
            }
            String id = attribute(attrs, "id");
            boolean named = inLabel > 0 || has(attrs, "aria-label") || has(attrs, "aria-labelledby") || (id != null && labelled.contains(id));
            if (!named) {
                found.add(name + ": a field has no label: <" + tag + attrs.stripTrailing() + ">");
            }
        }
        return found;
    }

    private static boolean needsALabel(String tag, String attrs) {
        if (!tag.equals("input")) {
            return true;
        }
        String type = attribute(attrs, "type");
        return type == null || !List.of("hidden", "submit", "button", "image", "reset").contains(type.toLowerCase());
    }

    /** What is wrong with the shell of one page template (not fragments.html), as readable lines. */
    static List<String> shellProblems(String name, String html) {
        List<String> found = new ArrayList<>();
        int pageHead = html.indexOf("fragments :: pageHead(");
        int nav = html.indexOf("fragments :: nav(");
        int main = html.indexOf("<main id=\"content\"");
        int mainEnd = html.indexOf("</main>");
        int footer = html.indexOf("fragments :: footer");
        if (pageHead < 0) {
            found.add(name + ": does not use fragments :: pageHead(");
        }
        if (nav < 0) {
            found.add(name + ": does not use fragments :: nav( (the header with the skip link and the menu)");
        }
        if (main < 0) {
            found.add(name + ": has no <main id=\"content\"> for the skip link to land on");
        }
        if (nav >= 0 && main >= 0 && nav > main) {
            found.add(name + ": the header and menu are inside <main>");
        }
        if (footer < 0 || mainEnd < 0 || footer < mainEnd) {
            found.add(name + ": fragments :: footer is not after </main> (it is the contentinfo landmark, outside main)");
        }
        return found;
    }

    /** What is wrong with the shell fragments (fragments.html): the skip link first in the header, before the one menu. */
    static List<String> fragmentProblems(String html) {
        List<String> found = new ArrayList<>();
        int header = html.indexOf("<header th:fragment=\"nav(");
        int skip = html.indexOf("class=\"skip-link\" href=\"#content\"");
        int nav = html.indexOf("<nav ");
        if (header < 0) {
            found.add("fragments.html: the nav(current) fragment is not a <header>");
        }
        int list = html.indexOf("class=\"menu-list\"");
        if (skip < 0 || nav < 0 || skip < nav || (list >= 0 && skip > list)) {
            found.add("fragments.html: the skip link to #content is not the first link of the <nav>, before the menu list");
        }
        if (html.replaceAll("(?s)<!--.*?-->", "").split("<nav[\\s>]", -1).length != 2) {
            found.add("fragments.html: exactly one <nav> is allowed (a second one is also picked by ~{fragments :: nav})");
        }
        return found;
    }

    private static List<Path> templates() throws IOException {
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            return files.filter(file -> file.toString().endsWith(".html")).sorted().toList();
        }
    }

    @Test
    void everyFieldOfEveryTemplateHasALabel() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : templates()) {
            found.addAll(unlabelled(file.getFileName().toString(), Files.readString(file)));
        }
        assertThat(found).as("fields without a label, aria-label or aria-labelledby").isEmpty();
    }

    @Test
    void everyPageUsesTheShellWithTheSkipLinkAndTheFooterOutsideMain() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : templates()) {
            String name = file.getFileName().toString();
            String html = Files.readString(file);
            if (name.equals("fragments.html")) {
                found.addAll(fragmentProblems(html));
            } else {
                found.addAll(shellProblems(name, html));
            }
        }
        assertThat(found).as("pages that break the shell").isEmpty();
    }

    @Test
    void theLabelGuardRefusesWhatItIsMeantToRefuse() {
        assertThat(unlabelled("bad", "<form><input type=\"text\" name=\"a\"></form>")).as("an input with no label").hasSize(1);
        assertThat(unlabelled("bad", "<form><label th:for=\"'a'\">A</label><select th:id=\"'b'\"></select></form>")).as("th:for that matches no th:id").hasSize(1);
        assertThat(unlabelled("bad", "<form><textarea name=\"t\"></textarea></form>")).as("a textarea with no label").hasSize(1);
        assertThat(unlabelled("bad", "<form><label>A</label><input id=\"a\"></form>")).as("a label that is not for the input").hasSize(1);
    }

    @Test
    void theLabelGuardAcceptsTheStyle() {
        String good = "<form><label class=\"check\"><input type=\"checkbox\" name=\"c\"> Yes</label><input type=\"hidden\" name=\"h\">"
                + "<input type=\"submit\" value=\"Go\"><input th:aria-label=\"#{x}\" name=\"q\"><input aria-labelledby=\"t\" name=\"r\">"
                + "<label th:for=\"'a'\">A</label><input th:id=\"'a'\" name=\"a\"><label for=\"b\">B</label><select id=\"b\"></select></form>";
        assertThat(unlabelled("good", good)).isEmpty();
    }

    @Test
    void theShellGuardRefusesWhatItIsMeantToRefuse() {
        String page = "<head th:replace=\"~{fragments :: pageHead(~{::title})}\"></head><nav th:replace=\"~{fragments :: nav('x')}\"></nav>"
                + "<main id=\"content\"></main><footer th:replace=\"~{fragments :: footer}\"></footer>";
        assertThat(shellProblems("good", page)).isEmpty();
        assertThat(shellProblems("bad", page.replace("</main><footer th:replace=\"~{fragments :: footer}\"></footer>",
                "<footer th:replace=\"~{fragments :: footer}\"></footer></main>"))).as("a footer inside main").hasSize(1);
        assertThat(shellProblems("bad", page.replace("<main id=\"content\">", "<main>"))).as("main without the id").hasSize(1);
        assertThat(shellProblems("bad", page.replace("fragments :: nav('x')", "x"))).as("no header and menu").hasSize(1);
        assertThat(fragmentProblems("<header th:fragment=\"nav(c)\"><nav id=\"menu\"><a class=\"skip-link\" href=\"#content\"></a><ul class=\"menu-list\"></ul></nav></header>")).isEmpty();
        assertThat(fragmentProblems("<nav th:fragment=\"nav(c)\" id=\"menu\"><a class=\"skip-link\" href=\"#content\"></a></nav>")).as("no header").isNotEmpty();
        assertThat(fragmentProblems("<header th:fragment=\"nav(c)\"><nav id=\"menu\"><ul class=\"menu-list\"></ul><a class=\"skip-link\" href=\"#content\"></a></nav></header>"))
                .as("the skip link after the menu list").isNotEmpty();
    }

    /** Pages whose chart has no name yet. The list only shrinks: a page that names its chart moves to {@code namedLineChart} (issue #729). */
    private static final Set<String> UNNAMED_CHARTS = Set.of("account.html", "build-up.html", "forecast.html");

    private static final Pattern PLAIN_LINE_CHART = Pattern.compile("fragments\\s*::\\s*lineChart\\(");
    private static final Pattern NAMED_LINE_CHART = Pattern.compile("fragments\\s*::\\s*namedLineChart\\(([^)]*)\\)");

    /** The templates that draw a line chart without a name, or name it with no key, as readable lines. */
    static List<String> chartProblems(String name, String html) {
        String text = html.replaceAll("(?s)<!--.*?-->", "");
        List<String> found = new ArrayList<>();
        if (!name.equals("fragments.html") && !UNNAMED_CHARTS.contains(name) && PLAIN_LINE_CHART.matcher(text).find()) {
            found.add(name + ": a line chart with no name: use fragments :: namedLineChart(chart, 'message.key')");
        }
        Matcher m = NAMED_LINE_CHART.matcher(text);
        while (m.find()) {
            if (!name.equals("fragments.html") && m.group(1).matches("(?s).*,\\s*null\\s*")) {
                found.add(name + ": a line chart named with null");
            }
        }
        return found;
    }

    @Test
    void everyLineChartOutsideTheListedPagesHasAName() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : templates()) {
            found.addAll(chartProblems(file.getFileName().toString(), Files.readString(file)));
        }
        assertThat(found).as("charts a screen reader cannot name").isEmpty();
    }

    @Test
    void theChartGuardRefusesWhatItIsMeantToRefuse() {
        assertThat(chartProblems("wealth.html", "<th:block th:replace=\"~{fragments :: lineChart(${c})}\"></th:block>")).as("an unnamed chart").hasSize(1);
        assertThat(chartProblems("wealth.html", "<th:block th:replace=\"~{fragments :: namedLineChart(${c}, null)}\"></th:block>")).as("a null name").hasSize(1);
        assertThat(chartProblems("wealth.html", "<th:block th:replace=\"~{fragments :: namedLineChart(${c}, 'wealth.history')}\"></th:block>")).isEmpty();
        assertThat(chartProblems("account.html", "<th:block th:replace=\"~{fragments :: lineChart(${c})}\"></th:block>")).as("listed").isEmpty();
    }
}
