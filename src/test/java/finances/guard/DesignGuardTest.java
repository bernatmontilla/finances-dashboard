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
 * reachable from the application. Issue #731 adds: no rule switches a focus ring off (except for what a template makes focusable with
 * {@code tabindex="-1"}), and every element a template makes focusable with {@code tabindex="0"} has a ring.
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
        assertThat(staleWords(ResourceBundle.getBundle("messages", java.util.Locale.ROOT))).as("messages that show the word stale: say out of date").isEmpty();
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

    /** The motion properties a stylesheet writes outside its {@code prefers-reduced-motion: reduce} block (issue #731: the block is where motion is switched off, never on). */
    static List<String> motionOutsideTheReducedBlock(String css) {
        String outside = COMMENT.matcher(css).replaceAll("").replaceAll("(?s)@media \\(prefers-reduced-motion: reduce\\).*?\\n\\}", "");
        List<String> found = new ArrayList<>();
        for (String property : List.of("transition", "animation", "@keyframes", "scroll-behavior")) {
            if (outside.contains(property)) {
                found.add(property);
            }
        }
        return found;
    }

    @Test
    void motionIsOnlyWrittenForPeopleWhoDidNotAskForLess() throws IOException {
        assertThat(motionOutsideTheReducedBlock(Files.readString(CSS))).as("motion outside the reduced-motion block").isEmpty();
    }

    @Test
    void motionOutsideTheReducedBlockIsFound() {
        assertThat(motionOutsideTheReducedBlock("a { transition: color 0.2s; }")).containsExactly("transition");
        assertThat(motionOutsideTheReducedBlock("html { scroll-behavior: smooth; }\n@keyframes spin { to { opacity: 1; } }\nb { animation: spin 1s; }"))
                .containsExactlyInAnyOrder("animation", "@keyframes", "scroll-behavior");
        assertThat(motionOutsideTheReducedBlock("@media (prefers-reduced-motion: reduce) {\n  *, a { animation: none; transition: none; scroll-behavior: auto; }\n}\n"
                + "/* a transition would go here */ a { color: red; }")).isEmpty();
    }

    /**
     * What a template makes focusable with {@code tabindex="-1"} (a heading or card that a script or an anchor moves focus to) and that therefore shows no
     * ring of its own: the selector without its pseudo-class, and the text of the template that proves it is still a {@code tabindex="-1"} target.
     */
    static final java.util.Map<String, String> RING_OFF_TARGETS = java.util.Map.of(
            ".card.one", "class=\"card one\" tabindex=\"-1\"",
            ".one-who", "class=\"one-who\" tabindex=\"-1\"",
            "section#current", "id=\"current\" class=\"card one\" tabindex=\"-1\"");

    /** The selectors of rules that switch an outline off ({@code none} or {@code 0}) on {@code :focus} or {@code :focus-visible}, except the {@code tabindex="-1"} targets. */
    static List<String> focusRingsSwitchedOff(String css) {
        List<String> found = new ArrayList<>();
        Matcher rule = Pattern.compile("([^{}]+)\\{([^{}]*)\\}").matcher(COMMENT.matcher(css).replaceAll(""));
        while (rule.find()) {
            if (!Pattern.compile("(?<![\\w-])outline(?:-style|-width)?\\s*:\\s*(?:none|0)(?![\\w.-])").matcher(rule.group(2)).find()) {
                continue;
            }
            for (String selector : rule.group(1).split(",")) {
                String one = selector.strip();
                if (one.matches(".*:focus(?:-visible|-within)?(?![\\w-]).*") && !RING_OFF_TARGETS.containsKey(one.replaceAll(":focus(?:-visible|-within)?(?![\\w-])", ""))) {
                    found.add(one + " switches the focus ring off");
                }
            }
        }
        return found;
    }

    @Test
    void noRuleSwitchesAFocusRingOff() throws IOException {
        assertThat(focusRingsSwitchedOff(Files.readString(CSS))).as("a focus ring switched off (issue #731)").isEmpty();
    }

    @Test
    void aFocusRingSwitchedOffIsFoundExceptOnATabindexMinusOneTarget() {
        assertThat(focusRingsSwitchedOff("a:focus-visible { outline: none; }")).singleElement().asString().contains("a:focus-visible");
        assertThat(focusRingsSwitchedOff(".x:focus { outline: 0 }")).hasSize(1);
        assertThat(focusRingsSwitchedOff("button:focus, button:focus-visible { padding: 0; outline: none; }")).hasSize(2);
        assertThat(focusRingsSwitchedOff(".one-who:focus, .card.one:focus-visible, section#current:focus { outline: none; }")).as("the listed targets").isEmpty();
        assertThat(focusRingsSwitchedOff(".menu:target { outline: none; } a:focus-visible { outline: 3px solid red; } .y { outline: none; }")).as("not a focus rule").isEmpty();
    }

    @Test
    void everyTargetThatMayShowNoRingIsStillATabindexMinusOneTargetOfATemplate() throws IOException {
        String templates = "";
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).toList()) {
                templates += Files.readString(file).replaceAll("\\s+", " ");
            }
        }
        for (var target : RING_OFF_TARGETS.entrySet()) {
            assertThat(templates).as(target.getKey() + " is listed as a target without a ring, so a template must make it tabindex=-1").contains(target.getValue());
        }
    }

    private static final java.util.Set<String> RING_FROM_BASE_RULES = java.util.Set.of("a", "button", "summary", "input", "select", "textarea");
    private static final Pattern TABINDEX_ZERO = Pattern.compile("(?is)<([a-z][a-z0-9]*)\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*?)\\btabindex=\"0\"((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)>");

    /** The elements a template makes focusable with {@code tabindex="0"} that no {@code :focus-visible} rule of the stylesheet reaches by its tag or by one of its classes. */
    static List<String> focusableWithoutARing(String name, String html, String css) {
        List<String> selectors = new ArrayList<>();
        Matcher rule = Pattern.compile("([^{}]+)\\{([^{}]*)\\}").matcher(COMMENT.matcher(css).replaceAll(""));
        while (rule.find()) {
            for (String selector : rule.group(1).split(",")) {
                if (selector.contains(":focus-visible")) {
                    String compound = selector.strip().replaceAll("\\s*:focus-visible.*$", "");
                    selectors.add(compound.substring(compound.lastIndexOf(' ') + 1));
                }
            }
        }
        List<String> found = new ArrayList<>();
        Matcher element = TABINDEX_ZERO.matcher(html.replaceAll("(?s)<!--.*?-->", ""));
        while (element.find()) {
            String tag = element.group(1).toLowerCase(java.util.Locale.ROOT);
            if (RING_FROM_BASE_RULES.contains(tag)) {
                continue;
            }
            List<String> reached = new ArrayList<>(List.of(tag));
            Matcher classes = Pattern.compile("(?<![\\w:-])class=\"([^\"]*)\"").matcher(element.group(2) + " " + element.group(3));
            while (classes.find()) {
                for (String token : classes.group(1).trim().split("\\s+")) {
                    reached.add("." + token);
                    reached.add(tag + "." + token);
                }
            }
            if (selectors.stream().noneMatch(reached::contains)) {
                found.add(name + ": a <" + tag + "> with tabindex=\"0\" has no :focus-visible rule for its tag or classes");
            }
        }
        return found;
    }

    @Test
    void everyElementATemplateMakesFocusableHasARing() throws IOException {
        String css = Files.readString(CSS);
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).sorted().toList()) {
                found.addAll(focusableWithoutARing(file.getFileName().toString(), Files.readString(file), css));
            }
        }
        assertThat(found).as("focusable elements without a focus ring (issue #731)").isEmpty();
    }

    @Test
    void aFocusableElementWithoutARingIsFound() {
        String css = "a:focus-visible { outline: 3px solid red; } .inbox tbody tr:focus-visible { outline: 3px solid red; } .ring:focus-visible { outline: 3px solid red; }";
        assertThat(focusableWithoutARing("bad.html", "<div class=\"x\" tabindex=\"0\"></div>", css)).hasSize(1);
        assertThat(focusableWithoutARing("bad.html", "<li th:id=\"'a'\" tabindex=\"0\"></li>", css)).hasSize(1);
        assertThat(focusableWithoutARing("bad.html", "<li th:if=\"${a > b}\" tabindex=\"0\"></li>", css)).as("a > inside an attribute").hasSize(1);
        assertThat(focusableWithoutARing("good.html", "<tr th:each=\"r : ${rows}\" tabindex=\"0\"></tr><div class=\"a ring\" tabindex=\"0\"></div><a href=\"#\" tabindex=\"0\">x</a>"
                + "<h2 tabindex=\"-1\"></h2>", css)).isEmpty();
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
        assertThat(signsInMessages(ResourceBundle.getBundle("messages", java.util.Locale.ROOT), SIGN_ALLOWED)).as("a message with a sign before a placeholder").isEmpty();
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

    /**
     * Issue #839 (WCAG 1.4.4 and 1.4.10, hand walk of every page): a figure that carries words ("Received 27,500.00", "Progress: 12,000.00 of 15,000.00", the
     * consent line of a bank) may wrap at its spaces, or the page scrolls sideways at 320 px and at 200% text. The single signed amount stays on one line
     * (its sign and its number must not part), so the fix is in these rules and in the templates that name the figure with a word.
     */
    @Test
    void aFigureThatCarriesWordsWrapsAtItsSpacesAndTheScopeSwitchFitsAt320() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(css).contains(".amount.wraps { white-space: normal; }").contains(".goal-row .amount { white-space: normal; }")
                .contains(".bank-row .nowrap { white-space: normal; }");
        // The same walk: a link beside a figure is 24 px high at least (WCAG 2.5.8), and the Date head of the transactions table holds "newest first".
        assertThat(css).contains(".row-detail a, .meta a { display: inline-block; padding-block: var(--space-1); }")
                .contains(".table.transactions-table th.col-date { width: 8.5rem; }");
        Matcher scopeLinks = Pattern.compile("(?m)^\\.scope-switch a \\{([^}]*)\\}").matcher(css);
        assertThat(scopeLinks.find()).as("the rule of the links of the scope switch").isTrue();
        assertThat(scopeLinks.group(1)).as("its words stay whole: a link that may wrap breaks \"Private\" in the middle at 360 px").contains("white-space: nowrap");
        assertThat(css).as("at 320 px the padding of the options shrinks so the switch fits").contains("@media (max-width: 21rem) { .scope-switch a { padding: 0 var(--space-1); } }");
        for (String template : List.of("yearly-review", "monthly-review", "income")) {
            String html = Files.readString(Path.of("src/main/resources/templates/" + template + ".html"));
            assertThat(html).as(template + ": the received figure names itself with a word").contains("<strong class=\"amount wraps\" th:text=\"#{");
        }
        assertThat(Files.readString(Path.of("src/main/resources/templates/yearly-review.html"))).contains("<dd class=\"amount wraps\">").contains("<td class=\"amount wraps\">");
    }

    /**
     * The tidy-up of issue #846: text that is left out of a total keeps its full colour (an opacity made it 4.29:1), and a category that shares the colour
     * of another one has another shape, as a dot and as a bar.
     */
    @Test
    void whatIsNotCountedStaysReadableAndASharedCategoryColourHasItsOwnShape() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(css).doesNotContainPattern("\\.notcounted[^{]*\\{[^}]*opacity");
        assertThat(rule(css, ".dot.cat-alt, .cat-alt .dot")).contains("background: transparent").contains("border: 3px solid var(--cat)");
        assertThat(css).containsPattern("\\.cat-alt [^{]*\\.review-bar \\.fill[^{]*\\{[^}]*fill-opacity[^}]*stroke: var\\(--cat\\)");
    }

    /** The bar at the bottom of a phone gives a long label its width, and takes a second row instead of hiding an entry when large text needs more than the screen (issue #871). */
    @Test
    void theLabelsOfThePhoneMenuNeverRunIntoEachOther() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(rule(css, ".menu-list")).contains("flex-wrap: wrap").contains("container-type: inline-size").doesNotContain("overflow");
        assertThat(rule(css, ".menu-list > li")).contains("flex: 1 0 auto");
        assertThat(css).containsPattern("(?s)@container \\(max-width: 15\\.25rem\\) \\{\\s*\\.menu-list > li \\{ flex-basis: 22%; \\}\\s*\\.menu-list > li > a \\{ min-height: min\\(var\\(--tap\\), 44px\\);[^}]*white-space: nowrap;");
    }

    /**
     * Issue #844 (the hand walk of #839 at {@code html { font-size: 200% }} and 360 px, where 41 of 75 demo pages scrolled sideways): the layout gives way
     * by the width of the list or card itself, because a media query in rem still counts the browser's 16 px. Each cause found is a line here: the select,
     * the scope switch, the check labels, a date and a phrase that stay together while they can, a row whose amount does not fit, a date row, the big
     * numbers, a figure that carries words, the budget bar and the balance history.
     */
    @Test
    void textAt200PercentOnAPhoneNeverMakesAPageScrollSideways() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(rule(css, ".field select")).as("a select is never wider than its card").contains("min-width: min(12rem, 100%)").contains("max-width: 100%");
        assertThat(rule(css, "label.check > span")).as("the text of a label with a box shrinks and wraps").contains("min-width: 0").contains("overflow-wrap: break-word");
        assertThat(rule(css, ".nowrap:not(td):not(p):not(a):not(.amount)")).as("a date stays whole while it fits and wraps at its spaces when it is wider than the line")
                .contains("display: inline-block").contains("max-width: 100%").contains("white-space: normal");
        assertThat(rule(css, "p.nowrap, a.nowrap")).as("a paragraph or a link wraps normally: a link is not made a block, its padding is written for an inline link").contains("white-space: normal");
        assertThat(rule(css, ".progress progress")).as("the bar of a budget is never wider than its card").contains("flex: 1 1 min(10rem, 100%)");
        assertThat(rule(css, ".budget-rows > li > *")).contains("max-width: 100%");
        assertThat(rule(css, "ul.rows, ul.date-rows, .headline-main, .summary-card, .transaction-summary, .need-card, .balance-history-wrap")).as("the containers that give way by their own width")
                .contains("container-type: inline-size");
        // rem in a container query is the page's real root size: a list under 14 rem puts the amount under the name, a date row and the scope switch under 16 rem.
        assertThat(css).containsPattern("(?s)@container \\(max-width: 14rem\\) \\{\\s*ul\\.rows > li \\{ grid-template-columns: minmax\\(0, 1fr\\); \\}\\s*ul\\.rows > li > \\.row-amount \\{[^}]*grid-row: 2");
        assertThat(css).containsPattern("(?s)@container \\(max-width: 16rem\\) \\{\\s*\\.scope-switch \\{ flex-wrap: wrap;");
        assertThat(css).containsPattern("(?s)@container \\(max-width: 16rem\\) \\{.*?\\.date-row > \\.amount, \\.date-row \\.date-row-amount \\{[^}]*grid-row: 3");
        assertThat(css).as("the balance history is a block per row when its three columns do not fit")
                .containsPattern("(?s)@container \\(max-width: 19\\.5rem\\) \\{\\s*table\\.balance-history, table\\.balance-history thead[^}]*display: block");
        assertThat(css).as("only in a card under 14 rem a big number takes the width of its card, so normal text keeps its size")
                .containsPattern("(?s)@container \\(max-width: 14rem\\) \\{[^@]*\\.headline-block \\.headline-number \\{ font-size: min\\(var\\(--headline-size-phone\\), 17cqi\\);[^@]*\\.summary-card \\.summary-number, \\.transaction-amount, \\.need-card \\.need-count \\{ font-size: min\\(var\\(--key-size\\), 17cqi\\);");
        for (String phrase : List.of(".row-detail .amount", ".goal-block p .amount", ".budgets .balance .amount", "p.scope-total .amount", ".amount.owed",
                "dl.fields dd.amount", "table.year-categories .amount", ".reservation-standing .amount")) {
            assertThat(css).as(phrase + " may wrap at its spaces").containsPattern("(?s)" + Pattern.quote(phrase) + "[^{]*\\{ white-space: normal; \\}");
        }
        // A plain figure (-€12.34) may break after its minus when it can wrap: no selector of a plain figure sets white-space: normal (review of #870).
        for (String plain : List.of(".decision-name .amount", ".history-groups .amount", ".several-rows .amount", ".owed-people .amount", "main p > .amount")) {
            // Only a rule that sets white-space: normal is refused: .decision-card .decision-name .amount is a block rule and keeps the nowrap of .amount.
            Matcher rules = Pattern.compile("([^{}]+)\\{([^}]*)\\}").matcher(css);
            while (rules.find()) {
                if (rules.group(1).contains(plain)) {
                    assertThat(rules.group(2)).as(plain + " is a plain figure and stays on one line: " + rules.group(1).strip()).doesNotContain("white-space: normal");
                }
            }
        }
        // The balance of an account (div.scope-total, the figure alone) is a plain figure too; only the worded <p class="scope-total"> lines may wrap (second review of #870).
        assertThat(css).as("a div.scope-total figure is plain: only p.scope-total may wrap").doesNotContain(", .scope-total .amount, ").doesNotContain("\n.scope-total .amount { white-space");
        assertThat(Files.readString(Path.of("src/main/resources/templates/forecast.html"))).as("the amount of a forecast line is its own nowrap figure, apart from the date")
                .contains("<span class=\"amount\" th:text=\"${line.amount}\">");
        assertThat(rule(css, "span.pending")).as("a pill moves whole to the next line").contains("display: inline-block").contains("max-width: 100%");
        assertThat(css).as("a total of a scope shrinks with a narrow screen, never below what it is at normal text").contains(".scope-total .amount { font-size: min(1.5rem, 8vw);");
        assertThat(css).as("a single amount stays on one line").contains(".amount { font-variant-numeric: tabular-nums; white-space: nowrap; }");
        assertThat(Files.readString(Path.of("src/main/resources/templates/fragments.html"))).as("the balance history is inside its container")
                .contains("<div th:fragment=\"balanceHistoryTable(rows)\" class=\"balance-history-wrap\">");
    }

    /** The rule of one selector in the stylesheet without comments: its body, or fails. {@code selector} is matched at the start of a line or after a media block's indent. */
    private static String rule(String css, String selector) {
        Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(selector) + " \\{([^}]*)\\}").matcher(css);
        assertThat(m.find()).as("the rule " + selector).isTrue();
        return m.group(1);
    }

    /**
     * The rough spots of the hand walk of #839 (issue #845): a name breaks only at its spaces, the account of a row is read in full, the date row puts its
     * amount under the name on a phone and the box of a history group sits beside its name. Each is a rule of the stylesheet.
     */
    @Test
    void theRoughSpotsOfThePhoneAndLaptopLayoutAreFixedInTheStylesheet() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(rule(css, ".account-rows > li")).as("an account row wraps its amount under the name when the name would be squeezed").contains("flex-wrap: wrap")
                .doesNotContain("grid-template-columns");
        assertThat(rule(css, ".account-rows .row-name")).as("a name breaks at its spaces").contains("overflow-wrap: break-word");
        assertThat(rule(css, ".transactions-table .only-phone")).as("the date and the account are never cut").doesNotContain("text-overflow").doesNotContain("max-width: 60%")
                .doesNotContain("overflow: hidden");
        assertThat(rule(css, ".transactions-table .who-sub")).contains("flex-wrap: wrap");
        assertThat(css).as("below 30rem the amount of a date row goes under its name").containsPattern("(?s)@media \\(max-width: 29\\.99rem\\) \\{[^@]*\\.date-row \\.date-row-amount \\{[^}]*grid-column: 2");
        assertThat(css).as("the box of a history group beats the rule of every label with a box").contains(".history-groups .who .group-tick {");
        assertThat(rule(css, ".history-groups .who")).contains("display: flex");
        assertThat(css).as("from 64rem every control of a group has its own place, with or without a suggestion").contains(".history-groups .pick { grid-column: 4; grid-row: 1; margin-top: 0; }");
    }

    /** The template elements that are a {@code notice} with a message, as {class list, message key}: one tag at a time, read from its attributes. */
    static List<String[]> noticesWithAMessage(String template) {
        List<String[]> found = new ArrayList<>();
        Matcher tag = Pattern.compile("<[a-z0-9]+\\s[^<>]*?class=\"([^\"]*\\bnotice\\b[^\"]*)\"[^<>]*?th:text=\"#\\{([a-zA-Z0-9_.]+)").matcher(template);
        while (tag.find()) {
            found.add(new String[] {tag.group(1), tag.group(2)});
        }
        return found;
    }

    /** The messages used in a warning notice that start with a warning sign of their own (issue #851: the component draws it). */
    static List<String> warningMessagesWithTheirOwnSign(List<String[]> notices, ResourceBundle messages) {
        List<String> found = new ArrayList<>();
        for (String[] notice : notices) {
            if (notice[0].contains("warning") && messages.containsKey(notice[1]) && messages.getString(notice[1]).stripLeading().startsWith("\u26A0")) {
                found.add(notice[1]);
            }
        }
        return found;
    }

    @Test
    void aWarningNoticeDrawsItsOwnSignAndItsMessageDoesNotRepeatIt() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(css).as("the warning component draws the sign").containsPattern("\\.notice\\.warning::before \\{[^}]*content: \"\\\\26A0\"");
        ResourceBundle messages = ResourceBundle.getBundle("messages", java.util.Locale.ROOT);
        List<String[]> notices = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/resources/templates"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".html")).toList()) {
                notices.addAll(noticesWithAMessage(Files.readString(file)));
            }
        }
        assertThat(notices).as("notices with a message were found").isNotEmpty();
        assertThat(warningMessagesWithTheirOwnSign(notices, messages)).as("messages of a notice warning that start with a sign").isEmpty();
        assertThat(notices.stream().filter(n -> n[1].equals("goals.account.shortfall")).toList()).as("the four places of the goal shortfall").hasSize(4)
                .allSatisfy(n -> assertThat(n[0]).as("the shortfall is a warning").contains("warning"));
    }

    @Test
    void aWarningMessageWithItsOwnSignIsFound() throws IOException {
        ResourceBundle bundle = new java.util.PropertyResourceBundle(new java.io.StringReader("a=\\u26A0 Careful\nb=Careful"));
        List<String[]> notices = noticesWithAMessage("<p class=\"notice warning\" th:text=\"#{a}\"></p><p class=\"notice warning\" th:text=\"#{b}\"></p><p class=\"notice\" th:text=\"#{a}\"></p>");
        assertThat(notices).hasSize(3);
        assertThat(warningMessagesWithTheirOwnSign(notices, bundle)).containsExactly("a");
    }

    /** The help mark keeps its whole 44 px box (issue #851): no negative block margin shrinks it to the drawn circle. */
    @Test
    void theHelpMarkIsAFullTapTarget() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        assertThat(rule(css, "details.help > summary")).contains("margin-block: 0");
        assertThat(css).containsPattern("details\\[data-badge\\] > summary, details\\.stale > summary, details\\.help > summary \\{[^}]*min-height: var\\(--tap\\)");
    }

    /** A row of tabs that scrolls sideways shows a shadow on the side that has more, in CSS only (issue #851). */
    @Test
    void theTabRowShowsWhereThereAreMoreTabs() throws IOException {
        String css = COMMENT.matcher(Files.readString(CSS)).replaceAll("");
        String tabs = rule(css, ".tabs");
        assertThat(tabs).contains("overflow-x: auto").contains("local").contains("scroll");
        assertThat(tabs.split("local", -1).length - 1).as("one cover for each edge, scrolling with the content").isEqualTo(2);
    }
}
