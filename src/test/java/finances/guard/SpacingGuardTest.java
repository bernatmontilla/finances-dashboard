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
 * Spacing in {@code app.css} is written with the {@code --space-*} steps (issues #347 and #511). A spacing property (margin, padding, gap, inset and
 * the offsets) never holds a literal rem value: neither one that equals a step (0.25, 0.5, 0.75, 1, 1.5 or 2 rem) nor an off-step one (0.125, 0.3125,
 * 0.375, 0.625 or 1.25 rem), which was rounded to the nearest step, a tie upwards (#511).
 * The token block defines the steps with custom properties, which are not spacing properties, so it passes by itself.
 */
class SpacingGuardTest {

    private static final Path CSS = Path.of("src/main/resources/static/app.css");

    private static final Pattern DECLARATION = Pattern
            .compile("(?<![\\w.#-])(?:margin|padding|gap|row-gap|column-gap|inset|top|right|bottom|left|scroll-padding|scroll-margin)(?:-[a-z-]+)?\\s*:([^;}]*)");
    private static final Pattern STEP = Pattern.compile("(?<![\\w.])-?(?:0\\.125|0\\.25|0\\.3125|0\\.375|0\\.5|0\\.625|0\\.75|1|1\\.25|1\\.5|2)rem(?![\\w.])");
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);

    /** One entry per literal step value inside a spacing declaration, naming the line and the value. */
    static List<String> violations(String css) {
        String code = blankComments(css);
        List<String> found = new ArrayList<>();
        Matcher declaration = DECLARATION.matcher(code);
        while (declaration.find()) {
            Matcher step = STEP.matcher(declaration.group(1));
            while (step.find()) {
                int offset = declaration.start(1) + step.start();
                int line = 1 + (int) code.substring(0, offset).chars().filter(c -> c == '\n').count();
                found.add("line " + line + ": " + step.group().strip() + " in `" + declaration.group().strip() + "`");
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
    void theStylesheetWritesEveryStepValueAsAToken() throws IOException {
        assertThat(violations(Files.readString(CSS))).as("literal spacing steps in app.css: use var(--space-N)").isEmpty();
    }

    @Test
    void aLiteralStepValueIsFoundAndNamed() {
        assertThat(violations("a { margin: 0 0 1rem; }")).singleElement().asString().contains("line 1").contains("1rem");
        assertThat(violations("a { gap: 0.25rem 0.75rem; }")).hasSize(2);
        assertThat(violations("a { margin: -0.5rem 0; }")).singleElement().asString().contains("-0.5rem");
        assertThat(violations("a { inset: 0.5rem; }")).singleElement().asString().contains("0.5rem");
        assertThat(violations("a { padding: 0.625rem 0 0.625rem 2rem; }")).hasSize(3);
        assertThat(violations("a { padding: 0 0.125rem 0 0.3125rem; margin: 0.375rem; padding-left: 1.25rem; }")).hasSize(4);
        assertThat(violations("a {\n  margin-top: 1.5rem;\n}")).singleElement().asString().contains("line 2");
        assertThat(violations("a { scroll-margin-top: 1rem; }")).singleElement().asString().contains("scroll-margin-top").contains("1rem");
    }

    @Test
    void whatIsNotSpacingPasses() {
        String css = """
                a { min-height: 2.75rem; width: 15rem; font-size: 1rem; line-height: 1.5rem; border-radius: 0.5rem; padding: var(--space-3) 0; }
                @media (min-width: 64rem) { b { margin: var(--space-4) calc(-1 * var(--space-2)); padding: 0 var(--space-1) 11rem var(--space-5); } }
                /* margin: 1rem in a comment */
                c { border-top: 1rem solid; clip-path: inset(50%); }
                .top:hover { font-size: 1rem; }
                """;
        assertThat(violations(css)).isEmpty();
    }

    @Test
    void theTokenBlockThatDefinesTheStepsPasses() {
        String css = ":root { --space-1: 0.25rem; --space-2: 0.5rem; --space-3: 0.75rem; --space-4: 1rem; --space-5: 1.5rem; --space-6: 2rem; }";
        assertThat(violations(css)).isEmpty();
    }
}
