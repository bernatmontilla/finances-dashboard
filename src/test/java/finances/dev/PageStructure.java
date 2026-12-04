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
 * A plain scan of the text (no HTML parser), like the other page tests.
 */
final class PageStructure {

    private static final Pattern HEADING = Pattern.compile("<h([1-6])[\\s>]");
    private static final Pattern SVG = Pattern.compile("<svg\\b[^>]*>");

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
        return found;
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
