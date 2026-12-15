package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.ResourceBundle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * What the files of the new look (issue #722) must keep, found by reading them: the interface says <em>out of date</em> and never <em>stale</em>
 * (the word stays in code and in PRODUCT.md), every focus ring is 3 px, nothing moves when the system says reduce, and the parts page of the demo is not
 * reachable from the application.
 */
class DesignGuardTest {

    private static final Path CSS = Path.of("src/main/resources/static/app.css");
    private static final Pattern COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");

    /** The message keys whose value says "stale" in any case. */
    static List<String> staleWords(ResourceBundle messages) {
        List<String> found = new ArrayList<>();
        for (String key : Collections.list(messages.getKeys())) {
            if (messages.getString(key).toLowerCase(java.util.Locale.ROOT).contains("stale")) {
                found.add(key);
            }
        }
        return found;
    }

    @Test
    void noMessageValueSaysStale() {
        assertThat(staleWords(ResourceBundle.getBundle("messages"))).as("messages that show the word stale: say out of date").isEmpty();
    }

    @Test
    void aMessageWithTheWordInAnyCaseIsFound() throws java.io.IOException {
        ResourceBundle bundle = new java.util.PropertyResourceBundle(new java.io.StringReader("a=Fine\nb=The figure is Stale\nc=go STALE\nd=stalemate"));
        assertThat(staleWords(bundle)).containsExactlyInAnyOrder("b", "c", "d");
    }

    /** The selectors of the rules that set an outline and whose selector names {@code :focus-visible}, with the outline width. */
    static List<String> focusRingsNotThreePixels(String css) {
        List<String> found = new ArrayList<>();
        Matcher rule = Pattern.compile("([^{}]+)\\{([^{}]*)\\}").matcher(COMMENT.matcher(css).replaceAll(""));
        while (rule.find()) {
            if (!rule.group(1).contains(":focus-visible")) {
                continue;
            }
            Matcher outline = Pattern.compile("(?<![\\w-])outline\\s*:\\s*([0-9.]+)px").matcher(rule.group(2));
            while (outline.find()) {
                if (!outline.group(1).equals("3")) {
                    found.add(rule.group(1).strip() + " has an outline of " + outline.group(1) + "px");
                }
            }
        }
        return found;
    }

    @Test
    void everyFocusRingIsThreePixels() throws IOException {
        String css = Files.readString(CSS);
        assertThat(css).contains(":focus-visible");
        assertThat(focusRingsNotThreePixels(css)).isEmpty();
    }

    @Test
    void aThinnerFocusRingIsFound() {
        assertThat(focusRingsNotThreePixels("a:focus-visible { outline: 2px solid var(--accent); }")).hasSize(1);
        assertThat(focusRingsNotThreePixels("a:focus-visible { outline: 3px solid var(--accent); } b { outline: 1px solid red; }")).isEmpty();
    }

    @Test
    void theStylesheetHasAReducedMotionBlockThatStopsMotion() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        int block = css.indexOf("@media (prefers-reduced-motion: reduce)");
        assertThat(block).as("a prefers-reduced-motion: reduce block").isNotNegative();
        String body = css.substring(block, css.indexOf("\n}", block));
        assertThat(body).contains("animation: none").contains("transition: none").contains("scroll-behavior: auto");
    }

    @Test
    void motionIsOnlyWrittenForPeopleWhoDidNotAskForLess() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        String outsideTheReducedBlock = css.replaceAll("(?s)@media \\(prefers-reduced-motion: reduce\\).*?\\n\\}", "");
        for (String property : List.of("transition", "animation", "@keyframes", "scroll-behavior")) {
            assertThat(outsideTheReducedBlock).as(property + " outside the reduced-motion block").doesNotContain(property);
        }
    }

    @Test
    void nothingInTheApplicationRefersToThePartsPageOfTheDemo() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            for (Path file : files.filter(Files::isRegularFile).filter(f -> f.toString().matches(".*\\.(java|html|js|css)")).toList()) {
                String text = Files.readString(file);
                if (text.contains("DemoPartsPage") || text.contains("/demo/parts") || text.contains("DemoPartsViews")) {
                    found.add(file.toString());
                }
            }
        }
        assertThat(found).as("files in src/main that refer to the demo's parts page").isEmpty();
    }

    /**
     * The files of the web layer, by path, that write a date or month format of their own: only {@code DateText} may (issues #736, #826). A month
     * or day name made by hand ({@code getDisplayName(}) or an ISO formatter counts as one.
     */
    static List<String> dateFormatsOutsideDateText(Path web) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(web)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).filter(f -> !f.getFileName().toString().equals("DateText.java")).toList()) {
                String text = Files.readString(file);
                for (String formatter : List.of("DateTimeFormatter.ofPattern(", "ISO_LOCAL_DATE", "ISO_DATE", "getDisplayName(")) {
                    if (text.contains(formatter)) {
                        found.add(file + " uses " + formatter);
                    }
                }
            }
        }
        return found;
    }

    @Test
    void onlyDateTextFormatsADateOrATimeForAPage() throws IOException {
        assertThat(dateFormatsOutsideDateText(Path.of("src/main/java/finances/web"))).as("a page text has one date format: DateText").isEmpty();
    }

    @Test
    void aDateFormatOfItsOwnInAViewIsFound(@org.junit.jupiter.api.io.TempDir Path web) throws IOException {
        Files.writeString(web.resolve("DateText.java"), "DateTimeFormatter.ofPattern(\"d MMM\")");
        Files.writeString(web.resolve("SomeViews.java"), "class SomeViews { static final var F = DateTimeFormatter.ofPattern(\"yyyy-MM-dd HH:mm\"); }");
        Files.writeString(web.resolve("OtherViews.java"), "class OtherViews { var f = DateTimeFormatter.ISO_LOCAL_DATE; }");
        Files.writeString(web.resolve("MonthViews.java"), "class MonthViews { String s = month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH); }");
        Files.writeString(web.resolve("YearMonthViews.java"), "class YearMonthViews { var f = DateTimeFormatter.ofPattern(\"yyyy-MM\"); }");
        Files.writeString(web.resolve("FineViews.java"), "class FineViews { String s = DateText.longDate(day) + DateText.monthAndYear(month); }");
        assertThat(dateFormatsOutsideDateText(web)).hasSize(4).anyMatch(m -> m.contains("SomeViews")).anyMatch(m -> m.contains("OtherViews"))
                .anyMatch(m -> m.contains("MonthViews") && m.contains("getDisplayName(")).anyMatch(m -> m.contains("YearMonthViews"));
    }

    /** The templates that format a date or a month themselves (issue #826): the page reads a text that {@code DateText} made, never formats in the template. */
    static List<String> dateFormatsInTemplates(Path templates) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(templates)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).toList()) {
                String text = Files.readString(file);
                for (String formatter : List.of("#temporals", "#dates.format")) {
                    if (text.contains(formatter)) {
                        found.add(file + " uses " + formatter);
                    }
                }
            }
        }
        return found;
    }

    @Test
    void noTemplateFormatsADateOrAMonthItself() throws IOException {
        assertThat(dateFormatsInTemplates(Path.of("src/main/resources/templates"))).as("a template shows the text DateText made").isEmpty();
    }

    @Test
    void aTemplateThatFormatsAMonthItselfIsFound(@org.junit.jupiter.api.io.TempDir Path templates) throws IOException {
        Files.writeString(templates.resolve("bad.html"), "<p th:text=\"${#temporals.format(month, 'MMMM yyyy')}\"></p>");
        Files.writeString(templates.resolve("fine.html"), "<p th:text=\"${view.monthText}\"></p>");
        assertThat(dateFormatsInTemplates(templates)).hasSize(1).anyMatch(m -> m.contains("bad.html"));
    }

    /** A sign (plus, U+2212 or hyphen), maybe a space and a euro sign, then a Thymeleaf expression, inside a {@code |...|} literal or a quoted literal joined with {@code +}. */
    private static final Pattern SIGN_BEFORE_EXPRESSION = Pattern.compile(
            "\\|(?:[^|]*\\s)?[+\u2212-]\\s?\u20ac?\\s?\\$\\{|'(?:[^']*\\s)?[+\u2212-]\\s?\u20ac?\\s?'\\s*\\+\\s*\\$\\{");

    /** A sign, maybe a space and a euro sign, directly before a message placeholder. */
    private static final Pattern SIGN_BEFORE_PLACEHOLDER = Pattern.compile("(?:^|\\s)[+\u2212-]\\s?\u20ac?\\s?\\{\\d");

    /**
     * The templates that write the sign of an amount themselves (issue #823): the sign comes from {@code AmountText.signed} only. Found by reading the
     * files, line by line.
     */
    static List<String> signsInTemplates(Path templates) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(templates)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (SIGN_BEFORE_EXPRESSION.matcher(lines.get(i)).find()) {
                        found.add(file + ":" + (i + 1) + " puts a sign before an expression");
                    }
                }
            }
        }
        return found;
    }

    /** The message keys whose value puts a sign before a placeholder, except the keys in {@code allowed}. */
    static List<String> signsInMessages(ResourceBundle messages, List<String> allowed) {
        List<String> found = new ArrayList<>();
        for (String key : Collections.list(messages.getKeys())) {
            if (!allowed.contains(key) && SIGN_BEFORE_PLACEHOLDER.matcher(messages.getString(key)).find()) {
                found.add(key);
            }
        }
        return found;
    }

    /** {@code buildup.minus} is an operator in the build-up sum, not the direction of a transaction (docs/decisions/823-signed-amounts.md). */
    private static final List<String> SIGN_ALLOWED = List.of("buildup.minus");

    @Test
    void noTemplateAndNoMessageWritesTheSignOfAnAmount() throws IOException {
        assertThat(signsInTemplates(Path.of("src/main/resources/templates"))).as("a sign comes from AmountText.signed only").isEmpty();
        assertThat(signsInMessages(ResourceBundle.getBundle("messages"), SIGN_ALLOWED)).as("a message with a sign before a placeholder").isEmpty();
    }

    @Test
    void aSignWrittenByATemplateOrAMessageIsFound(@org.junit.jupiter.api.io.TempDir Path templates) throws IOException {
        Files.writeString(templates.resolve("a.html"), "<span th:text=\"|\u2212 ${x}|\"></span>\n<span th:text=\"'+ ' + ${x}\"></span>\n");
        Files.writeString(templates.resolve("b.html"), "<span th:text=\"|+${x}|\"></span>\n<b th:text=\"|\u2212 \u20ac${x}|\"></b>\n");
        Files.writeString(templates.resolve("fine.html"), "<span th:text=\"${row.amount}\"></span>\n<p>\u2212 \u20ac43.21</p>\n"
                + "<i th:id=\"'name-' + ${row.id}\" th:for=\"|row-${id}|\"></i>\n");
        assertThat(signsInTemplates(templates)).hasSize(4).noneMatch(m -> m.contains("fine.html"));

        ResourceBundle bundle = new java.util.PropertyResourceBundle(new java.io.StringReader(
                "a=\u2212{0}\nb=Paid +{0}\nc=\u2212 \u20ac{1}\nbuildup.minus=\u2212{0}\nd=\u2212 \u20ac43.21\ne=Amount {0} of {1}\nf=range {0}-{1}"));
        assertThat(signsInMessages(bundle, SIGN_ALLOWED)).containsExactlyInAnyOrder("a", "b", "c");
    }
}
