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
 * The one form style (issue #316): every visible control is in a {@code div.field} that has a label for it before it, no hint sits beside the control (it is
 * behind the "?"), and a form has one primary button. Checked on the templates of the Settings group; the other forms follow in their own issue.
 */
class FormStyleGuardTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    /** Every template: the style applies to all forms (#474), the Settings group first (#316). `fragments` holds the rule offer form. */
    static List<String> inScope() throws IOException {
        try (var all = Files.list(TEMPLATES)) {
            return all.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".html")).map(n -> n.substring(0, n.length() - ".html".length())).sorted().toList();
        }
    }

    private static final Pattern TOKEN = Pattern.compile("(?is)<(/?)(div|form|label|input|select|textarea|button|span)\\b([^>]*)>");

    /** What is wrong with the forms of one template (its text), as readable lines. Empty when it follows the style. */
    static List<String> problems(String name, String html) {
        String text = html.replaceAll("(?s)<!--.*?-->", "");
        List<String> found = new ArrayList<>();
        // The open divs, innermost last: whether each is a field and whether a label for a control has been seen in it.
        List<boolean[]> divs = new ArrayList<>();
        int primaries = 0;
        boolean inForm = false;
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            boolean closing = !m.group(1).isEmpty();
            String tag = m.group(2).toLowerCase();
            String attrs = m.group(3);
            switch (tag) {
                case "div" -> {
                    if (closing) {
                        if (!divs.isEmpty()) {
                            divs.remove(divs.size() - 1);
                        }
                    } else if (!attrs.endsWith("/")) {
                        divs.add(new boolean[] {attrs.matches("(?is).*\\bclass=\"([^\"]*\\s)?field(\\s[^\"]*)?\".*"), false});
                    }
                }
                case "form" -> {
                    if (closing) {
                        if (primaries > 1) {
                            found.add(name + ": a form has " + primaries + " primary buttons (one is allowed; the others are secondary, link or danger)");
                        }
                        inForm = false;
                    } else {
                        inForm = true;
                        primaries = 0;
                    }
                }
                case "label" -> {
                    if (!closing && attrs.matches("(?is).*\\b(th:)?for=.*")) {
                        field(divs).ifPresent(f -> f[1] = true);
                    }
                }
                case "span" -> {
                    if (!closing && attrs.matches("(?is).*class=\"[^\"]*\\bmuted\\b[^\"]*\".*") && field(divs).isPresent()) {
                        found.add(name + ": a hint (span.muted) sits in a field; fold it behind the \"?\" (fragment help)");
                    }
                }
                case "button" -> {
                    if (!closing && inForm && !attrs.matches("(?is).*class=\"[^\"]*\\b(secondary|link|danger)\\b[^\"]*\".*")) {
                        primaries++;
                    }
                }
                default -> {
                    if (!closing && isVisibleControl(tag, attrs)) {
                        var f = field(divs);
                        boolean named = attrs.matches("(?is).*\\b(th:)?aria-label=.*");
                        if (f.isEmpty() || !(f.get()[1] || named)) {
                            found.add(name + ": a control is not in a div.field after a label for it: <" + tag + attrs.strip() + ">");
                        }
                    }
                }
            }
        }
        return found;
    }

    private static java.util.Optional<boolean[]> field(List<boolean[]> divs) {
        for (int i = divs.size() - 1; i >= 0; i--) {
            if (divs.get(i)[0]) {
                return java.util.Optional.of(divs.get(i));
            }
        }
        return java.util.Optional.empty();
    }

    private static boolean isVisibleControl(String tag, String attrs) {
        if (tag.equals("select") || tag.equals("textarea")) {
            return true;
        }
        Matcher type = Pattern.compile("(?is)\\btype=\"([^\"]*)\"").matcher(attrs);
        String kind = type.find() ? type.group(1).toLowerCase() : "text";
        return !(kind.equals("hidden") || kind.equals("checkbox") || kind.equals("radio"));
    }

    @Test
    void everyFormFollowsTheFormStyle() throws IOException {
        List<String> found = new ArrayList<>();
        for (String name : inScope()) {
            found.addAll(problems(name, Files.readString(TEMPLATES.resolve(name + ".html"))));
        }
        assertThat(found).as("forms that break the form style (issues #316, #474)").isEmpty();
    }

    @Test
    void theGuardRefusesWhatItIsMeantToRefuse() {
        assertThat(problems("bad", "<form><p><label for=\"a\">A</label><input id=\"a\" name=\"a\"></p></form>")).as("a control outside a field").hasSize(1);
        assertThat(problems("bad", "<form><div class=\"field\"><input id=\"a\" name=\"a\"></div></form>")).as("a field without its label").hasSize(1);
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><input id=\"a\"><span class=\"muted\">hint</span></div></form>"))
                .as("a hint beside the control").hasSize(1);
        assertThat(problems("bad", "<form><button type=\"submit\">One</button><button type=\"submit\">Two</button></form>")).as("two primary buttons").hasSize(1);
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><select id=\"a\"></select></div><div class=\"field\"><select id=\"b\"></select></div></form>"))
                .as("the second field has no label of its own").hasSize(1);
    }

    @Test
    void aControlWithItsOwnAriaLabelInAFieldIsLabelled() {
        assertThat(problems("good", "<form><div class=\"field\"><select name=\"c\" th:aria-label=\"#{x}\"></select></div></form>")).isEmpty();
        assertThat(problems("bad", "<form><select name=\"c\" th:aria-label=\"#{x}\"></select></form>")).as("still has to be in a field").hasSize(1);
    }

    @Test
    void theGuardAcceptsTheStyle() {
        String good = "<form><div class=\"field\"><div class=\"field-head\"><label th:for=\"'a'\">A</label></div><input th:id=\"'a'\" name=\"a\">"
                + "<p class=\"field-error\">x</p></div><input type=\"hidden\" name=\"h\"><label class=\"check\"><input type=\"checkbox\" name=\"c\"></label>"
                + "<button type=\"submit\">Save</button><button type=\"submit\" class=\"secondary\">Other</button><a href=\"/\">Cancel</a></form>";
        assertThat(problems("good", good)).isEmpty();
    }
}
