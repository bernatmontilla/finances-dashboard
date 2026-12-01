package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The colours of {@code app.css} keep WCAG 2.2 AA contrast, in light and in dark (issue #302). The two {@code :root} blocks of the
 * stylesheet are read; every colour token must be a {@code #rrggbb} value in both, and every listed pair is measured. Colours are not
 * money, so {@code double} is fine here (hard rule 8 is about amounts).
 */
class ContrastGuardTest {

    private static final Path CSS = Path.of("src/main/resources/static/app.css");
    private static final double TEXT = 4.5;
    private static final double UI = 3.0;

    private static final List<String> TOKENS = List.of("bg", "surface", "text", "muted", "line", "control-line", "accent", "accent-fg", "in", "over",
            "over-bg", "over-fg", "attention", "planned", "cat-1", "cat-2", "cat-3", "cat-4", "cat-5", "cat-6", "cat-7", "cat-8");

    private record Pair(String foreground, String background, double minimum) {}

    private static final List<Pair> PAIRS = pairs();

    private static List<Pair> pairs() {
        List<Pair> pairs = new ArrayList<>();
        for (String on : List.of("bg", "surface")) {
            for (String text : List.of("text", "muted", "accent", "in", "over", "attention", "planned")) {
                pairs.add(new Pair(text, on, TEXT));
            }
            pairs.add(new Pair("control-line", on, UI)); // the border of a field
            pairs.add(new Pair("accent", on, UI)); // the focus outline
        }
        pairs.add(new Pair("accent-fg", "accent", TEXT));
        pairs.add(new Pair("over-fg", "over", TEXT));
        pairs.add(new Pair("over", "over-bg", TEXT));
        pairs.add(new Pair("text", "over-bg", TEXT));
        for (int i = 1; i <= 8; i++) {
            pairs.add(new Pair("cat-" + i, "surface", UI));
        }
        return pairs;
    }

    /** The relative luminance of WCAG 2.2, from a {@code #rrggbb} value. */
    static double luminance(String hex) {
        double[] channel = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            channel[i] = c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channel[0] + 0.7152 * channel[1] + 0.0722 * channel[2];
    }

    static double contrast(String first, String second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /** The colour tokens (name without the two dashes) of the nth {@code :root} block of the stylesheet. */
    private static Map<String, String> tokens(String css, int block) {
        Matcher root = Pattern.compile(":root\\s*\\{([^}]*)\\}").matcher(css);
        String body = null;
        for (int i = 0; i <= block; i++) {
            assertThat(root.find()).as("the stylesheet has :root block number %d (light, then dark)", block + 1).isTrue();
            body = root.group(1);
        }
        Map<String, String> found = new LinkedHashMap<>();
        Matcher declaration = Pattern.compile("--([a-z0-9-]+)\\s*:\\s*([^;]+);").matcher(body);
        while (declaration.find()) {
            found.put(declaration.group(1), declaration.group(2).trim());
        }
        return found;
    }

    private static List<String> failures(String css) {
        List<String> failures = new ArrayList<>();
        String[] modes = {"light", "dark"};
        for (int mode = 0; mode < modes.length; mode++) {
            Map<String, String> colours = tokens(css, mode);
            boolean complete = true;
            for (String token : TOKENS) {
                String value = colours.get(token);
                if (value == null || !value.matches("#[0-9a-fA-F]{6}")) {
                    failures.add(modes[mode] + ": --" + token + " must be a #rrggbb value, found " + value);
                    complete = false;
                }
            }
            if (!complete) {
                continue;
            }
            for (Pair pair : PAIRS) {
                double ratio = contrast(colours.get(pair.foreground()), colours.get(pair.background()));
                if (ratio < pair.minimum()) {
                    failures.add(String.format("%s: --%s on --%s is %.2f:1, needs %.1f:1", modes[mode], pair.foreground(), pair.background(), ratio,
                            pair.minimum()));
                }
            }
            long distinct = java.util.stream.IntStream.rangeClosed(1, 8).mapToObj(i -> colours.get("cat-" + i).toLowerCase()).distinct().count();
            if (distinct != 8) {
                failures.add(modes[mode] + ": the eight category colours must all differ");
            }
        }
        return failures;
    }

    @Test
    void everyTextAndUiPairOfTheStylesheetKeepsWcagAaInLightAndDark() throws IOException {
        assertThat(failures(Files.readString(CSS))).isEmpty();
    }

    @Test
    void aTokenMissingFromTheDarkBlockFails() throws IOException {
        String css = Files.readString(CSS);
        int dark = css.indexOf(":root", css.indexOf(":root") + 1);
        String withoutMuted = css.substring(0, dark) + css.substring(dark).replaceFirst("--muted:[^;]*;", "");
        assertThat(failures(withoutMuted)).anyMatch(f -> f.startsWith("dark: --muted"));
    }

    @Test
    void aMutedColourBelowFourPointFiveFailsAndNamesThePairAndTheMode() throws IOException {
        String css = Files.readString(CSS).replaceFirst("--muted:\\s*#[0-9a-fA-F]{6};", "--muted: #8a94a0;");
        assertThat(failures(css)).anyMatch(f -> f.startsWith("light: --muted on --bg is"));
    }

    @Test
    void theContrastFormulaMatchesWcag() {
        assertThat(contrast("#000000", "#ffffff")).isEqualTo(21.0, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(contrast("#ffffff", "#000000")).isEqualTo(21.0, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(contrast("#0f766e", "#0f766e")).isEqualTo(1.0, org.assertj.core.data.Offset.offset(0.0001));
    }

    @Test
    void theStylesheetUsesNoHexColourOutsideItsTwoTokenBlocks() throws IOException {
        String css = Files.readString(CSS);
        String outside = css.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll(":root\\s*\\{[^}]*\\}", "");
        assertThat(Pattern.compile("#[0-9a-fA-F]{3,8}\\b").matcher(outside).find()).as("a hex colour outside the :root blocks").isFalse();
        for (String gone : List.of("--fg", "--danger", "--danger-bg", "--owed", "--incoming")) {
            assertThat(css).doesNotContainPattern(Pattern.quote(gone) + "(?![a-z-])");
        }
    }
}
