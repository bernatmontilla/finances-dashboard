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

    /** The files of the web layer, by path, that write a date format of their own: only {@code DateText} may (issue #736). */
    static List<String> dateFormatsOutsideDateText(Path web) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(web)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).filter(f -> !f.getFileName().toString().equals("DateText.java")).toList()) {
                String text = Files.readString(file);
                for (String formatter : List.of("DateTimeFormatter.ofPattern(", "ISO_LOCAL_DATE")) {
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
        Files.writeString(web.resolve("FineViews.java"), "class FineViews { String s = DateText.longDate(day); }");
        assertThat(dateFormatsOutsideDateText(web)).hasSize(2).anyMatch(m -> m.contains("SomeViews")).anyMatch(m -> m.contains("OtherViews"));
    }
}
