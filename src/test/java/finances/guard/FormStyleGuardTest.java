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
 * The one form style (issues #316 and #728): every visible control is in a {@code div.field} that has a label for it before it, the hint is a sentence under the
 * field (a {@code p.field-hint} that the control names in {@code aria-describedby}; no "?" button in a form, no hint beside the control), a form has one primary
 * button, and nothing destructive is the filled {@code button.danger}. Checked on every template; Settings is left for its own issue (#730).
 */
class FormStyleGuardTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    /** Every template: the style applies to all forms (#474), the Settings group first (#316). `fragments` holds the rule offer form. */
    static List<String> inScope() throws IOException {
        try (var all = Files.list(TEMPLATES)) {
            return all.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".html")).map(n -> n.substring(0, n.length() - ".html".length())).sorted().toList();
        }
    }

    private static final Pattern TOKEN = Pattern.compile("(?is)<(/?)(div|form|label|input|select|textarea|button|span|p|fieldset)\\b([^>]*)>");
    private static final Pattern HELP_FRAGMENT = Pattern.compile("(?is)fragments\\s*::\\s*(help|helpWith)\\b");
    /** A plain id or aria-describedby that holds an expression: Thymeleaf does not evaluate it, the page renders the text (needs th:id or th:attr). */
    private static final Pattern UNEVALUATED = Pattern.compile("(?is)(?<![\\w:-])(id|aria-describedby)=\"[^\"]*(\\$\\{|')[^\"]*\"");
    private static final Pattern FORM_TAG = Pattern.compile("(?is)<(/?)form\\b");

    /** An open div: whether it is a field, whether a label for a control has been seen in it, the ids of its hints and the attributes of its controls. */
    private static final class Div {
        final boolean field;
        boolean labelled;
        final List<String> hintIds = new ArrayList<>();
        final StringBuilder controls = new StringBuilder();

        Div(boolean field) {
            this.field = field;
        }
    }

    /** The scope is a word of this product: every form that asks for it says under it whose money is meant (issue #865). */
    @Test
    void everyScopeFieldHasAHint() throws IOException {
        Pattern scope = Pattern.compile("choices\\('scope'[^\"]*?,\\s*(null|'[\\w.]+')\\)\\}");
        int fields = 0;
        for (String name : inScope()) {
            String text = Files.readString(TEMPLATES.resolve(name + ".html"));
            Matcher m = scope.matcher(text);
            while (m.find()) {
                fields++;
                assertThat(m.group(1)).as(name).isNotEqualTo("null");
            }
        }
        assertThat(fields).as("scope fields found").isGreaterThanOrEqualTo(6);
    }

    /** What is wrong with the forms of one template (its text), as readable lines. Empty when it follows the style. */
    static List<String> problems(String name, String html) {
        String text = html.replaceAll("(?s)<!--.*?-->", "");
        List<String> found = new ArrayList<>();
        Matcher unevaluated = UNEVALUATED.matcher(text);
        while (unevaluated.find()) {
            found.add(name + ": " + unevaluated.group(1) + " holds an expression that is not evaluated (use th:" + (unevaluated.group(1).equals("id") ? "id" : "attr") + "): "
                    + unevaluated.group());
        }
        // The open divs, innermost last: whether each is a field and whether a label for a control has been seen in it.
        List<Div> divs = new ArrayList<>();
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
                            Div closed = divs.remove(divs.size() - 1);
                            for (String id : closed.hintIds) {
                                if (!closed.controls.toString().matches("(?is).*\\baria-describedby=.*" + Pattern.quote(id) + ".*")) {
                                    found.add(name + ": the hint #" + id + " is not named in the aria-describedby of a control of its field");
                                }
                            }
                        }
                    } else if (!attrs.endsWith("/")) {
                        divs.add(new Div(attrs.matches("(?is).*\\bclass=\"([^\"]*\\s)?field(\\s[^\"]*)?\".*")));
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
                        field(divs).ifPresent(f -> f.labelled = true);
                    }
                }
                case "span" -> {
                    if (!closing && attrs.matches("(?is).*class=\"[^\"]*\\bmuted\\b[^\"]*\".*") && field(divs).isPresent()) {
                        found.add(name + ": a hint (span.muted) sits in a field; it is a sentence under the control (p.field-hint)");
                    }
                }
                case "p" -> {
                    if (!closing && attrs.matches("(?is).*class=\"[^\"]*\\bfield-hint\\b[^\"]*\".*")) {
                        Matcher id = Pattern.compile("(?is)(?<![\\w:-])(th:)?id=\"([^\"]+)\"").matcher(attrs);
                        if (field(divs).isEmpty()) {
                            found.add(name + ": a hint (p.field-hint) is not in a field");
                        } else if (!id.find()) {
                            found.add(name + ": a hint (p.field-hint) has no id for the control's aria-describedby");
                        } else {
                            if (id.group(1) == null) {
                                field(divs).get().hintIds.add(id.group(2));
                            }
                        }
                    }
                }
                case "button" -> {
                    if (!closing && attrs.matches("(?is).*class=\"[^\"]*\\bdanger\\b[^\"]*\".*") && !attrs.matches("(?is).*class=\"[^\"]*\\blink\\b[^\"]*\".*")) {
                        found.add(name + ": a filled danger button; a destructive answer is outlined (button.destructive)");
                    }
                    if (!closing && inForm && !attrs.matches("(?is).*class=\"[^\"]*\\b(secondary|outlined|destructive|link|danger)\\b[^\"]*\".*")) {
                        primaries++;
                    }
                }
                default -> {
                    if (!closing && (tag.equals("input") || tag.equals("select") || tag.equals("textarea") || tag.equals("fieldset"))) {
                        field(divs).ifPresent(f -> f.controls.append(' ').append(attrs));
                    }
                    if (!closing && !tag.equals("fieldset") && isVisibleControl(tag, attrs)) {
                        var f = field(divs);
                        boolean named = attrs.matches("(?is).*\\b(th:)?aria-label=.*");
                        if (f.isEmpty() || !(f.get().labelled || named)) {
                            found.add(name + ": a control is not in a div.field after a label for it: <" + tag + attrs.strip() + ">");
                        }
                    }
                }
            }
        }
        found.addAll(helpInForm(name, text));
        return found;
    }

    /** The "?" (fragment help or helpWith) inside a form: the hint is a sentence under the field instead (#728). */
    private static List<String> helpInForm(String name, String text) {
        List<String> found = new ArrayList<>();
        Matcher forms = FORM_TAG.matcher(text);
        int open = -1;
        List<int[]> ranges = new ArrayList<>();
        while (forms.find()) {
            if (forms.group(1).isEmpty()) {
                open = forms.start();
            } else if (open >= 0) {
                ranges.add(new int[] {open, forms.start()});
                open = -1;
            }
        }
        Matcher help = HELP_FRAGMENT.matcher(text);
        while (help.find()) {
            for (int[] r : ranges) {
                if (help.start() > r[0] && help.start() < r[1]) {
                    found.add(name + ": a \"?\" (fragment " + help.group(1) + ") sits inside a form; its text is the hint under the field (p.field-hint)");
                }
            }
        }
        return found;
    }

    private static java.util.Optional<Div> field(List<Div> divs) {
        for (int i = divs.size() - 1; i >= 0; i--) {
            if (divs.get(i).field) {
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
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><input id=\"a\"><details th:replace=\"~{fragments :: help('a', 'b')}\"></details></div></form>"))
                .as("a ? inside a form").hasSize(1);
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><input id=\"a\"><p class=\"field-hint\" id=\"a-hint\">x</p></div></form>"))
                .as("a hint no control names").hasSize(1);
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><input id=\"a\"><p class=\"field-hint\">x</p></div></form>"))
                .as("a hint without an id").hasSize(1);
        assertThat(problems("bad", "<form><button type=\"submit\" class=\"danger\">Remove</button></form>")).as("a filled danger button").hasSize(1);
        assertThat(problems("bad", "<form><button type=\"submit\" class=\"filled\">Save</button><button type=\"submit\" class=\"filled\">Other</button></form>"))
                .as("two filled buttons are two primary buttons").hasSize(1);
    }

    @Test
    void anIdOrDescribedbyThatIsAnExpressionButNotEvaluatedIsRefused() {
        assertThat(problems("bad", "<form><div class=\"field\"><label for=\"a\">A</label><select id=\"a\" aria-describedby=\"'a-' + ${r.id}-hint\"></select>"
                + "<p class=\"field-hint\" id=\"'a-' + ${r.id}-hint\">x</p></div></form>")).as("both are written plain").hasSize(2);
        assertThat(problems("good", "<form><div class=\"field\"><label for=\"a\">A</label><select id=\"a\" th:attr=\"aria-describedby=${'a-' + r.id + '-hint'}\"></select>"
                + "<p class=\"field-hint\" th:id=\"${'a-' + r.id + '-hint'}\">x</p></div></form>")).isEmpty();
    }

    @Test
    void theNewPartsAreAccepted() {
        String good = "<form><div class=\"field\"><label for=\"a\">A</label><input id=\"a\" aria-describedby=\"a-hint\"><p class=\"field-hint\" id=\"a-hint\">x</p></div>"
                + "<fieldset class=\"choices\"><legend>L</legend><label class=\"choice-box\"><input type=\"radio\" name=\"s\" value=\"x\"></label></fieldset>"
                + "<button type=\"submit\" class=\"filled\">Save</button><button type=\"submit\" class=\"outlined\">Other</button>"
                + "<button type=\"submit\" class=\"destructive\">Remove</button><a class=\"button\" href=\"/\">Cancel</a></form>";
        assertThat(problems("good", good)).isEmpty();
        assertThat(problems("good", "<form><button class=\"danger\">x</button><details th:replace=\"~{fragments :: help('a', 'b')}\"></details></form>"))
                .as("no page is exempt any more (#730)").hasSize(2);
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
