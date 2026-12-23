package finances.dev;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a rendered page needs so that a screen reader and a keyboard can use it (issue #317): one {@code h1}, the landmarks {@code header},
 * {@code nav}, {@code main} and {@code footer} once each and in that order with the footer outside {@code main}, no heading level that
 * goes down by skipping a level, and every {@code svg} either named with {@code role="img"}, or hidden from a screen reader and then either a
 * bar that repeats the figures written beside it (its class has a token that ends in {@code bar} or {@code bars}, like {@code budget-bar}) or inside a figure with a caption (the line chart).
 * Issue #731 adds two more: every link ({@code a} with an {@code href}), {@code button} and {@code summary} has a name (an {@code aria-label}, an
 * {@code aria-labelledby}, or text with a letter or a digit once what is {@code aria-hidden} is left out: a sign alone is no name), and no card holds two
 * filled buttons (the one main action of a card; a card inside a card counts on its own).
 * A plain scan of the text (no HTML parser), like the other page tests.
 */
final class PageStructure {

    private static final Pattern HEADING = Pattern.compile("<h([1-6])[\\s>]");
    private static final Pattern SVG = Pattern.compile("<svg\\b[^>]*>");

    private static final Pattern CONTROL = Pattern.compile("(?is)<(a|button|summary)\\b([^>]*)>(.*?)</\\1>");
    private static final Pattern OPENING = Pattern.compile("(?is)<([a-z][a-z0-9]*)\\b[^>]*?\\bclass=\"([^\"]*)\"[^>]*>");

    private PageStructure() {
    }

    static List<String> problems(String name, String html) {
        List<String> found = new ArrayList<>();
        int h1 = count(html, "<h1[\\s>]");
        if (h1 != 1) {
            found.add(name + ": " + h1 + " h1 elements, expected one");
        }
        for (String tag : List.of("header", "nav", "main", "footer")) {
            int tags = count(html, "<" + tag + "[\\s>]");
            if (tags != 1) {
                found.add(name + ": " + tags + " <" + tag + "> elements, expected one");
            }
        }
        int header = html.indexOf("<header");
        int nav = html.indexOf("<nav");
        int main = html.indexOf("<main");
        int mainEnd = html.indexOf("</main>");
        int footer = html.indexOf("<footer");
        if (!(header >= 0 && header < nav && nav < main && main < mainEnd && mainEnd < footer)) {
            found.add(name + ": the landmarks are not header, nav, main, then footer after </main>");
        }
        int previous = 0;
        Matcher heading = HEADING.matcher(html);
        while (heading.find()) {
            int level = Integer.parseInt(heading.group(1));
            if (previous > 0 && level > previous + 1) {
                found.add(name + ": a heading goes from h" + previous + " to h" + level);
            }
            previous = level;
        }
        Matcher svg = SVG.matcher(html);
        while (svg.find()) {
            String tag = svg.group();
            boolean named = tag.contains("role=\"img\"") && (tag.contains("aria-label=") || tag.contains("aria-labelledby="));
            boolean hidden = tag.contains("aria-hidden=\"true\"");
            boolean bar = hidden && Pattern.compile("class=\"([^\"]*[\\s-])?bars?[\\s\"]").matcher(tag).find();
            boolean captioned = hidden && insideCaptionedFigure(html, svg.start());
            if (!named && !bar && !captioned) {
                found.add(name + ": an svg has no text alternative");
            }
        }
        found.addAll(unnamedControls(name, html));
        found.addAll(namesWithoutTheVisibleWords(name, html));
        found.addAll(cardsWithSeveralFilledButtons(name, html));
        return found;
    }

    /** The links, buttons and summaries with no name for a screen reader (issue #731). */
    static List<String> unnamedControls(String name, String html) {
        List<String> found = new ArrayList<>();
        Matcher control = CONTROL.matcher(html);
        while (control.find()) {
            String tag = control.group(1).toLowerCase(java.util.Locale.ROOT);
            String attributes = control.group(2);
            if (tag.equals("a") && !attributes.contains("href=")) {
                continue;
            }
            if (Pattern.compile("(?is)\\saria-label=\"[^\"]+\"").matcher(" " + attributes).find() || attributes.contains("aria-labelledby=")) {
                continue;
            }
            String inside = control.group(3)
                    .replaceAll("(?is)<([a-z][a-z0-9]*)\\b[^>]*aria-hidden=\"true\"[^>]*>.*?</\\1>", " ")
                    .replaceAll("(?is)<[a-z]+\\b[^>]*?aria-label=\"([^\"]+)\"[^>]*>", " $1 ")
                    .replaceAll("(?is)<img\\b[^>]*?\\balt=\"([^\"]+)\"[^>]*>", " $1 ")
                    .replaceAll("(?s)<[^>]*>", " ")
                    .replaceAll("&[a-zA-Z#0-9]+;", " ");
            if (!Pattern.compile("[\\p{L}\\p{N}]").matcher(inside).find()) {
                found.add(name + ": a <" + tag + "> has no name: " + control.group().replaceAll("\\s+", " ").strip());
            }
        }
        return found;
    }

    /**
     * The links, buttons and summaries whose {@code aria-label} does not have the words that are on the screen (WCAG 2.5.3, issue #846): who speaks to
     * the browser says what is written there. Case and white space do not count, and a sign without a letter or digit is no word.
     */
    static List<String> namesWithoutTheVisibleWords(String name, String html) {
        List<String> found = new ArrayList<>();
        Matcher control = CONTROL.matcher(html);
        while (control.find()) {
            Matcher label = Pattern.compile("(?is)\\saria-label=\"([^\"]+)\"").matcher(" " + control.group(2));
            if (!label.find()) {
                continue;
            }
            String visible = words(control.group(3).replaceAll("(?is)<([a-z][a-z0-9]*)\\b[^>]*aria-hidden=\"true\"[^>]*>.*?</\\1>", " ").replaceAll("(?s)<[^>]*>", " "));
            if (Pattern.compile("[\\p{L}\\p{N}]").matcher(visible).find() && !words(label.group(1)).contains(visible)) {
                found.add(name + ": the name \"" + label.group(1) + "\" does not have its visible words \"" + visible + "\"");
            }
        }
        return found;
    }

    private static String words(String text) {
        return text.replaceAll("&[a-zA-Z#0-9]+;", " ").replaceAll("[^\\p{L}\\p{N}]+", " ").strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** The cards that hold more than one element with the class {@code filled}, not counting a card inside them (issue #731). */
    static List<String> cardsWithSeveralFilledButtons(String name, String html) {
        List<int[]> cards = new ArrayList<>();
        List<Integer> filled = new ArrayList<>();
        Matcher opening = OPENING.matcher(html);
        while (opening.find()) {
            List<String> tokens = List.of(opening.group(2).trim().split("\\s+"));
            if (tokens.contains("filled")) {
                filled.add(opening.start());
            }
            if (tokens.contains("card")) {
                cards.add(new int[] {opening.start(), matchingClose(html, opening.group(1), opening.end())});
            }
        }
        List<String> found = new ArrayList<>();
        for (int[] card : cards) {
            long own = filled.stream().filter(at -> at >= card[0] && at < card[1])
                    .filter(at -> cards.stream().noneMatch(inner -> inner != card && inner[0] > card[0] && inner[0] <= at && at < inner[1])).count();
            if (own > 1) {
                found.add(name + ": a card holds " + own + " filled buttons, expected at most one: " + html.substring(card[0], Math.min(card[0] + 60, html.length())).replaceAll("\\s+", " "));
            }
        }
        return found;
    }

    /** Where the element opened before {@code from} closes: the index after its closing tag, counting other elements of the same name. */
    private static int matchingClose(String html, String tag, int from) {
        Matcher tags = Pattern.compile("(?i)<(/?)" + tag + "\\b").matcher(html);
        int depth = 1;
        int at = from;
        while (tags.find(at)) {
            depth += tags.group(1).isEmpty() ? 1 : -1;
            at = tags.end();
            if (depth == 0) {
                int close = html.indexOf('>', at);
                return close < 0 ? html.length() : close + 1;
            }
        }
        return html.length();
    }

    private static boolean insideCaptionedFigure(String html, int at) {
        int open = html.lastIndexOf("<figure", at);
        int closed = html.lastIndexOf("</figure>", at);
        if (open < 0 || closed > open) {
            return false;
        }
        int end = html.indexOf("</figure>", at);
        return end > 0 && html.substring(open, end).contains("<figcaption");
    }

    private static int count(String html, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(html);
        int n = 0;
        while (matcher.find()) {
            n++;
        }
        return n;
    }

    /** The scan itself is tested on small inline pages, so a page test that finds nothing means something. */
    static String shell(String main) {
        return "<header><nav></nav></header><main>" + main + "</main><footer></footer>";
    }
}
