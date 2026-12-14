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

    private static final List<String> TOKENS = List.of("bg", "surface", "text", "muted", "line", "control-line", "accent", "accent-fg", "soft", "headline",
            "headline-fg", "headline-over", "in", "over", "over-bg", "over-fg", "attention", "planned", "cat-1", "cat-2", "cat-3", "cat-4", "cat-5", "cat-6", "cat-7", "cat-8");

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
        // The soft background of the current menu item, a date tile and a hint (issue #722), and the headline block with its own text colour.
        for (String text : List.of("text", "muted", "accent")) {
            pairs.add(new Pair(text, "soft", TEXT));
        }
        pairs.add(new Pair("accent", "soft", UI)); // the focus ring on the current item or a date tile
        pairs.add(new Pair("control-line", "soft", UI));
        pairs.add(new Pair("headline-fg", "headline", TEXT));
        pairs.add(new Pair("headline-fg", "headline", UI)); // the focus ring inside the headline block
        pairs.add(new Pair("headline-over", "headline", TEXT)); // a negative number on Today (issue #724)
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

    /** The three blocks that hold colours: the light one, the dark one of a device that is dark (System) and the dark one of the chosen Dark (issue #305). */
    private static final String LIGHT_BLOCK = "(?m)^:root\\s*\\{([^}]*)\\}";
    private static final String DEVICE_DARK_BLOCK = ":root:not\\(\\[data-theme=\"light\"\\]\\)\\s*\\{([^}]*)\\}";
    private static final String CHOSEN_DARK_BLOCK = ":root\\[data-theme=\"dark\"\\]\\s*\\{([^}]*)\\}";

    /** The colour tokens (name without the two dashes) of the block that {@code selector} finds; fails when there is no such block. */
    private static Map<String, String> tokens(String css, String selector, String what) {
        Matcher block = Pattern.compile(selector).matcher(css);
        assertThat(block.find()).as("the stylesheet has the %s block", what).isTrue();
        Map<String, String> found = new LinkedHashMap<>();
        Matcher declaration = Pattern.compile("--([a-z0-9-]+)\\s*:\\s*([^;]+);").matcher(block.group(1));
        while (declaration.find()) {
            found.put(declaration.group(1), declaration.group(2).trim());
        }
        return found;
    }

    private static List<String> failures(String css) {
        List<String> failures = new ArrayList<>();
        String[] modes = {"light", "dark"};
        String[] selectors = {LIGHT_BLOCK, DEVICE_DARK_BLOCK};
        // The chosen Dark must be the very same colours as the device's dark, or Dark would look different from System on a dark device.
        if (!tokens(css, DEVICE_DARK_BLOCK, "dark (device)").equals(tokens(css, CHOSEN_DARK_BLOCK, "dark (chosen)"))) {
            failures.add("dark: the dark block of the device and the dark block of the chosen theme must hold the same tokens and values");
        }
        for (int mode = 0; mode < modes.length; mode++) {
            Map<String, String> colours = tokens(css, selectors[mode], modes[mode]);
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
    void theStylesheetUsesNoHexColourOutsideItsThreeTokenBlocks() throws IOException {
        String css = Files.readString(CSS);
        assertThat(hexOutsideTheBlocks(css)).as("a hex colour outside the three token blocks").isFalse();
        for (String gone : List.of("--fg", "--danger", "--danger-bg", "--owed", "--incoming")) {
            assertThat(css).doesNotContainPattern(Pattern.quote(gone) + "(?![a-z-])");
        }
    }

    private static boolean hexOutsideTheBlocks(String css) {
        String outside = css.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll(LIGHT_BLOCK, "").replaceAll(DEVICE_DARK_BLOCK, "").replaceAll(CHOSEN_DARK_BLOCK, "");
        return Pattern.compile("#[0-9a-fA-F]{3,8}\\b").matcher(outside).find();
    }

    @Test
    void aHexColourInAnyOtherRuleFailsEvenInTheLightThemeOverride() throws IOException {
        String css = Files.readString(CSS);
        assertThat(hexOutsideTheBlocks(css + "\n.x { color: #123456; }\n")).isTrue();
        assertThat(hexOutsideTheBlocks(css.replace(":root[data-theme=\"light\"] {", ":root[data-theme=\"light\"] { --bg: #ffffff;"))).isTrue();
    }

    @Test
    void theTwoDarkBlocksMustHoldTheSameTokensAndValues() throws IOException {
        String css = Files.readString(CSS);
        int chosen = css.indexOf(":root[data-theme=\"dark\"]");
        // The changed value follows the real dark background (issue #722), so the check does not depend on one colour; it is not a loosened check.
        String dark = tokens(css, CHOSEN_DARK_BLOCK, "dark (chosen)").get("bg");
        String other = dark.substring(0, 6) + (dark.charAt(6) == 'f' ? '0' : 'f');
        String changedValue = css.substring(0, chosen) + css.substring(chosen).replaceFirst("--bg:\\s*" + Pattern.quote(dark) + ";", "--bg: " + other + ";");
        assertThat(changedValue).isNotEqualTo(css);
        assertThat(failures(changedValue)).anyMatch(f -> f.startsWith("dark: the dark block of the device"));
        String missingToken = css.substring(0, chosen) + css.substring(chosen).replaceFirst("--cat-8:[^;]*;", "");
        assertThat(failures(missingToken)).anyMatch(f -> f.startsWith("dark: the dark block of the device"));
        assertThat(failures(css)).isEmpty();
    }

    @Test
    void theHeadlineBlockAndTheSoftBackgroundAreChecked() throws IOException {
        String css = Files.readString(CSS);
        // Text as dark as its background in the headline block fails, in light, and names the pair.
        String sameAsHeadline = css.replaceFirst("--headline-fg:\\s*#[0-9a-fA-F]{6};", "--headline-fg: #191b45;");
        assertThat(failures(sameAsHeadline)).anyMatch(f -> f.startsWith("light: --headline-fg on --headline is"));
        // A soft background that the text cannot be read on fails too.
        String darkSoft = css.replaceFirst("--soft:\\s*#[0-9a-fA-F]{6};", "--soft: #3b3f66;");
        assertThat(failures(darkSoft)).anyMatch(f -> f.startsWith("light: --text on --soft is"));
        assertThat(failures(css)).isEmpty();
    }

    @Test
    void theDesignValuesAreTheOnesInTheStylesheet() throws IOException {
        String css = Files.readString(CSS);
        assertThat(tokens(css, LIGHT_BLOCK, "light")).containsEntry("bg", "#f1f2f7").containsEntry("accent", "#4338ca");
        assertThat(tokens(css, DEVICE_DARK_BLOCK, "dark (device)")).containsEntry("bg", "#0c0e1d").containsEntry("accent", "#a5b4fc");
    }

    /**
     * Issue #724: text inside the headline block (and the small figures that sit on it) is read against {@code --headline}, so a rule there may only set
     * the block's own colours or {@code inherit}; a muted or amber colour there was 2.4:1 in light. The title of the number must be one of those too.
     */
    @Test
    void textInsideTheHeadlineBlockOnlyUsesTheBlocksOwnColours() throws IOException {
        String css = Files.readString(CSS).replaceAll("(?s)/\\*.*?\\*/", "");
        Matcher rule = Pattern.compile("([^{}]+)\\{([^}]*)\\}").matcher(css);
        int checked = 0;
        while (rule.find()) {
            for (String selector : rule.group(1).split(",")) {
                String sel = selector.strip();
                if (!(sel.startsWith(".headline-block ") || sel.startsWith(".headline-side ") || sel.startsWith(".scope-switch"))) {
                    continue;
                }
                Matcher color = Pattern.compile("(?<![-\\w])color\\s*:\\s*([^;]+)").matcher(rule.group(2));
                while (color.find()) {
                    checked++;
                    assertThat(color.group(1).strip()).as("the colour of `%s`", sel)
                            .isIn("inherit", "var(--headline-fg)", "var(--headline)", "var(--headline-over)");
                }
            }
        }
        assertThat(checked).as("rules with a colour were found").isPositive();
        assertThat(css).as("the title of the number has the block's text colour")
                .contains(".headline-block .headline-title { margin: var(--space-1) 0 0; font-weight: 600; color: var(--headline-fg); }");
    }
}
