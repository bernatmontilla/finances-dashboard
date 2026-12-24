package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Radius and repeated sizes in {@code app.css} are tokens (issues #512 and #513). {@code border-radius} never holds a rem literal (use {@code --radius-sm},
 * {@code --radius-md}, {@code --radius} or {@code --radius-lg}; a circle or a pill is {@code 50%} or {@code 999px}), and the tap target, the width of the
 * sidebar menu and the room under the phone menu are written as {@code var(--tap)}, {@code var(--menu-width)} and {@code var(--menu-clearance)}. Only the
 * token block holds the literals; a comment may name them.
 *
 * <p>Issue #731 adds the tap target rule: a {@code min-height} or {@code min-width} on a control (a rule whose last compound selector is an {@code a},
 * {@code button}, {@code summary}, {@code input}, {@code select}, {@code textarea} or {@code label}, or has a class {@code button} or one that ends in
 * {@code link}) is {@code var(--tap)}, {@code var(--button-height)} or a {@code calc} of them, never a px or rem literal. {@code min-width: 0} is the flex and
 * grid idiom that lets a cell shrink (it never makes a target smaller than its content), so it is free; {@code min-height: 0} on a control is allowed only
 * for the selectors in {@link #ZERO_HEIGHT}, each with the reason it holds by its nature.
 */
class SizeTokenGuardTest {

    private static final Path CSS = Path.of("src/main/resources/static/app.css");

    private static final Pattern RADIUS_LITERAL = Pattern.compile("border(?:-[a-z]+){0,2}-radius\\s*:[^;}]*?(?<![\\w.])[0-9.]+rem");
    private static final Pattern SIZE_LITERAL = Pattern.compile("(?<![\\w.-])(?:2\\.75|15|5\\.5)rem(?![\\w.])");
    /** The type tokens of issue #722 (17, 15, 34, 28, 21, 68, 48 and 40 px): a font-size that writes one of these values is written as the token instead. */
    private static final Pattern FONT_SIZE = Pattern.compile("(?<![\\w-])font-size\\s*:([^;}]*)");
    private static final Pattern TYPE_LITERAL = Pattern.compile("(?<![\\w.-])(?:1\\.0625|0\\.9375|2\\.125|1\\.75|1\\.3125|4\\.25|3|2\\.5)rem(?![\\w.])|(?<![\\w.-])(?:17|15|34|28|21|68|48|40)px(?![\\w.])");
    private static final Pattern TOKEN_DEFINITION = Pattern.compile("^\\s*--[a-z-]+\\s*:");
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);

    /** The controls that may have {@code min-height: 0}, with why. A new entry needs a reason that holds by its nature, and goes in the decision file (#731). */
    static final Map<String, String> ZERO_HEIGHT = Map.of(
            "button.link", "a button that looks like a link and sits inside a line of text (WCAG 2.5.8 inline exception)",
            ".skip-link:not(:focus)", "the skip link is a 1 px box until it has focus; with focus it is var(--tap) high",
            ".advances-table td a", "a link in a dense table row from the tablet width up: the row padding spaces the targets (WCAG 2.5.8 spacing); the hand walk of #839 looks at it",
            ".table.transactions-table th.sortable a", "a sort link in a table header from the tablet width up, same as the line above",
            ".table.transactions-table td a:not(.tag)", "a link in a table row from the tablet width up, same as the line above",
            ".table.transactions-table td a.tag", "a category in a table row from the tablet width up, same as the line above (30 px high, WCAG 2.2 AA asks 24)",
            ".table.transactions-table td.col-who a.who-link", "on a phone the link covers its whole row (its ::after), which is higher than any control");

    /** The controls that may have a {@code min-width} or {@code min-height} literal, with why: a width wider than a tap target, never a size below it. */
    static final Map<String, String> WIDE_LITERAL = Map.of(
            ".field select", "a select 12rem wide, or the width of its card when that is less: a width for the text, far above the tap size");

    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^{}]*)\\}");
    private static final Pattern MIN_SIZE = Pattern.compile("(?<![\\w-])(min-height|min-width)\\s*:\\s*([^;}]*)");
    private static final Pattern CONTROL = Pattern.compile("(?:^|[^\\w.#:\\[-])(?:a|button|summary|input|select|textarea|label)(?![\\w-])|\\.(?:button|[\\w-]*link)(?![\\w-])");
    private static final Pattern A_LENGTH = Pattern.compile("(?<![\\w.-])[0-9.]+(?:px|rem|em|ch|vw|vh|dvh|svh|lvh|cm|mm|pt|in)(?![\\w.])");

    /** One entry per radius literal and per literal of a tokenised size, naming the line. */
    static List<String> violations(String css) {
        String code = blankComments(css);
        List<String> found = new ArrayList<>();
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (TOKEN_DEFINITION.matcher(line).find()) {
                continue;
            }
            Matcher radius = RADIUS_LITERAL.matcher(line);
            while (radius.find()) {
                found.add("line " + (i + 1) + ": a radius literal, use a --radius token: " + radius.group().strip());
            }
            Matcher fontSize = FONT_SIZE.matcher(line);
            while (fontSize.find()) {
                Matcher type = TYPE_LITERAL.matcher(fontSize.group(1));
                while (type.find()) {
                    found.add("line " + (i + 1) + ": a font-size of " + type.group() + " is a type token (--text-base, --text-table, --title, --title-phone, --section, "
                            + "--headline-size, --headline-size-phone or --key-size)");
                }
            }
            Matcher size = SIZE_LITERAL.matcher(line);
            while (size.find()) {
                found.add("line " + (i + 1) + ": " + size.group() + " is a token (--tap, --menu-width or --menu-clearance)");
            }
        }
        return found;
    }

    /** Entries for each {@code min-height} and {@code min-width} on a control that is not the tap token (issue #731), naming the selector. */
    static List<String> tapProblems(String css) {
        List<String> found = new ArrayList<>();
        Matcher rule = RULE.matcher(blankComments(css));
        while (rule.find()) {
            for (String selector : splitSelectors(rule.group(1))) {
                if (!CONTROL.matcher(lastCompound(selector)).find()) {
                    continue;
                }
                Matcher size = MIN_SIZE.matcher(rule.group(2));
                while (size.find()) {
                    String property = size.group(1);
                    String value = size.group(2).replace("!important", "").strip();
                    boolean zero = value.matches("0(?:px|rem)?");
                    boolean token = value.contains("var(--tap)") || value.contains("var(--button-height)");
                    if (zero && property.equals("min-width") || token || !zero && !A_LENGTH.matcher(value).find()) {
                        continue;
                    }
                    if (zero && ZERO_HEIGHT.containsKey(selector) || !zero && WIDE_LITERAL.containsKey(selector)) {
                        continue;
                    }
                    found.add(selector + ": " + property + ": " + value + " is not the tap target (use var(--tap) or var(--button-height))");
                }
            }
        }
        return found;
    }

    private static List<String> splitSelectors(String selectors) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < selectors.length(); i++) {
            char c = selectors.charAt(i);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (c == ',' && depth == 0) {
                parts.add(selectors.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(selectors.substring(start));
        return parts.stream().map(part -> part.replaceAll("\\s+", " ").strip()).filter(part -> !part.isEmpty() && !part.startsWith("@")).toList();
    }

    /** What follows the last combinator that is outside parentheses: the element the rule styles. */
    private static String lastCompound(String selector) {
        int depth = 0;
        int cut = 0;
        for (int i = 0; i < selector.length(); i++) {
            char c = selector.charAt(i);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (depth == 0 && (c == ' ' || c == '>' || c == '+' || c == '~')) {
                cut = i + 1;
            }
        }
        return selector.substring(cut);
    }

    private static String blankComments(String css) {
        Matcher comment = COMMENT.matcher(css);
        StringBuilder out = new StringBuilder();
        while (comment.find()) {
            comment.appendReplacement(out, Matcher.quoteReplacement(comment.group().replaceAll("[^\\n]", " ")));
        }
        comment.appendTail(out);
        return out.toString();
    }

    @Test
    void theStylesheetUsesTheRadiusAndSizeTokens() throws IOException {
        assertThat(violations(Files.readString(CSS))).as("literal radius or tokenised size in app.css (issues #512, #513)").isEmpty();
    }

    @Test
    void everyControlOfTheStylesheetHasTheTapTargetNotALiteral() throws IOException {
        assertThat(tapProblems(Files.readString(CSS))).as("a min-height or min-width of a control that is not the tap token (issue #731)").isEmpty();
    }

    @Test
    void aTapTargetThatIsALiteralOrZeroIsFoundAndNamed() {
        assertThat(tapProblems(".x summary { min-height: 44px; }")).singleElement().asString().contains(".x summary").contains("44px");
        assertThat(tapProblems(".y a { min-width: 2rem; }")).hasSize(1);
        assertThat(tapProblems(".z button { min-height: 0; }")).hasSize(1);
        assertThat(tapProblems("@media (max-width: 40rem) {\n  .w input:not(.q), .w select { min-height: 2.75rem; }\n}")).as("every control of a list, inside a media block").hasSize(2);
        assertThat(tapProblems(".back-link { min-height: 3rem; }")).as("a class that is a link").hasSize(1);
        assertThat(tapProblems(".x a { min-height: 5dvh; } .y a { min-width: 1cm; }")).as("other length units").hasSize(2);
    }

    @Test
    void aTapTargetThatIsATokenAListedZeroOrNotAControlPasses() {
        assertThat(tapProblems(".x summary { min-height: var(--tap); }")).isEmpty();
        assertThat(tapProblems(".x a { min-height: calc(var(--tap) + 1px); min-width: var(--button-height); }")).isEmpty();
        assertThat(tapProblems("button.link { min-height: 0; }")).as("listed with its reason").isEmpty();
        assertThat(tapProblems(".x a { min-width: 0; }")).as("the shrink idiom").isEmpty();
        assertThat(tapProblems(".date-tile { min-height: 3.5rem; } .menu-count { min-width: 1.5rem; } .x > li { min-height: 0; }")).as("not controls").isEmpty();
        assertThat(tapProblems("/* .x a { min-height: 1px; } */ .field select { min-width: 12rem; }")).as("a comment, and a listed width").isEmpty();
    }

    @Test
    void theTokensAreDefinedOnce() throws IOException {
        String css = Files.readString(CSS);
        for (String token : List.of("--radius-sm", "--radius-md", "--radius", "--radius-lg", "--radius-control", "--radius-card", "--tap", "--button-height",
                "--menu-width", "--menu-clearance", "--text-base", "--text-table", "--title", "--title-phone", "--section", "--headline-size", "--headline-size-phone",
                "--key-size")) {
            assertThat(Pattern.compile("(?m)^\\s*" + token + "\\s*:").matcher(css).results().count()).as(token + " is defined once").isEqualTo(1);
        }
    }

    @Test
    void aLiteralIsFoundAndNamed() {
        assertThat(violations("a { border-radius: 0.25rem; }")).singleElement().asString().contains("line 1");
        assertThat(violations("a { border-top-left-radius: 0.75rem; }")).hasSize(1);
        assertThat(violations("a {\n  min-height: 2.75rem;\n}")).singleElement().asString().contains("line 2").contains("2.75rem");
        assertThat(violations("a { width: 15rem; padding-bottom: 5.5rem; }")).hasSize(2);
        assertThat(violations("a { min-height: calc(6rem + 2.75rem + 1px); }")).hasSize(1);
    }

    @Test
    void aTypeSizeWrittenAsALiteralIsFoundAndNamed() {
        assertThat(violations("h1 { font-size: 2.125rem; }")).singleElement().asString().contains("line 1").contains("2.125rem");
        assertThat(violations("a {\n  font-size: 0.9375rem;\n}")).singleElement().asString().contains("line 2");
        assertThat(violations("a { font-size: 17px; }")).hasSize(1);
        assertThat(violations("a { font: 17px/1.5 system-ui; font-size: clamp(1rem, 4.8vw, 2.5rem); }")).hasSize(1);
    }

    @Test
    void aSizeOutsideTheTypeTokensAndTheTokensThemselvesPass() {
        assertThat(violations(":root { --title: 2.125rem; }\nh1 { font-size: var(--title); }\na { font-size: 0.875rem; }\nb { font-size: 1.125rem; }")).isEmpty();
        assertThat(violations("a { width: 3rem; height: 2.5rem; line-height: 1.75rem; }")).isEmpty();
    }

    @Test
    void tokensCirclesPillsAndCommentsPass() {
        String css = """
                :root {
                  --tap: 2.75rem;
                  --menu-width: 15rem;
                  --radius-sm: 0.25rem; }
                a { border-radius: var(--radius); min-height: var(--tap); border-radius: 50%; border-radius: 999px; width: 2.5rem; height: 15.5rem; }
                /* every control is at least 2.75rem high; border-radius: 0.25rem */
                @media (min-width: 64rem) { b { padding-left: var(--menu-width); } }
                """;
        assertThat(violations(css)).isEmpty();
    }
}
