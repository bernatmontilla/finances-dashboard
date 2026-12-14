package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Radius and repeated sizes in {@code app.css} are tokens (issues #512 and #513). {@code border-radius} never holds a rem literal (use {@code --radius-sm},
 * {@code --radius-md}, {@code --radius} or {@code --radius-lg}; a circle or a pill is {@code 50%} or {@code 999px}), and the tap target, the width of the
 * sidebar menu and the room under the phone menu are written as {@code var(--tap)}, {@code var(--menu-width)} and {@code var(--menu-clearance)}. Only the
 * token block holds the literals; a comment may name them.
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
