package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Rules that can be checked by reading files (AGENTS.md): the build enforces them, not the review. */
class GuardTest {

    private static final Path MAIN = Path.of("src/main");
    private static final Path TEMPLATES = MAIN.resolve("resources/templates");
    private static final Path STATIC = MAIN.resolve("resources/static");

    /** The text files under {@code root}; the icons (PNG) hold no text to check. */
    private static List<Path> files(Path root) throws IOException {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).filter(file -> !file.toString().endsWith(".png")).sorted().toList();
        }
    }

    @Test
    void noTemplateOrStaticFileReferencesAnotherHost() throws IOException {
        Pattern url = Pattern.compile("(https?:)?//[A-Za-z0-9.-]+\\.[A-Za-z]{2,}|https?://", Pattern.CASE_INSENSITIVE);
        List<String> found = new ArrayList<>();
        List<Path> all = new ArrayList<>(files(TEMPLATES));
        all.addAll(files(STATIC));
        for (Path file : all) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (url.matcher(lines.get(i)).find()) {
                    found.add(file + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        assertThat(found).as("references to another host (PRODUCT invariant 2)").isEmpty();
    }

    /** What one template (its text) writes as a user-visible text instead of a message key, as readable lines (issue #731 made it a method with seeded examples). */
    static List<String> textLiterals(String name, String source) {
        List<String> found = new ArrayList<>();
        String html = source
                .replaceAll("(?s)<!--.*?-->", "")
                .replaceAll("(?s)<(script|style)\\b.*?</\\1>", "")
                .replaceAll("(?is)<!DOCTYPE[^>]*>", "");
        // Text comes from th:text / th:utext with an empty element body, so what is left once
        // the tags are gone must be white space.
        String text = html.replaceAll("(?s)<[^>]*>", "").replace("&nbsp;", " ").strip();
        if (!text.isEmpty()) {
            found.add(name + ": text outside a message key: " + text.lines().findFirst().orElse(""));
        }
        Matcher attribute = Pattern.compile("\\s(title|alt|placeholder|aria-label|label|value|data-label)=\"[^\"]+\"").matcher(html);
        while (attribute.find()) {
            found.add(name + ": literal attribute" + attribute.group().strip());
        }
        return found;
    }

    @Test
    void noTemplateHoldsAUserVisibleTextLiteral() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            found.addAll(textLiterals(file.toString(), Files.readString(file)));
        }
        assertThat(found).as("every text comes from messages.properties").isEmpty();
    }

    @Test
    void aTextLiteralInATemplateIsFound() {
        assertThat(textLiterals("bad.html", "<p>Hello</p>")).singleElement().asString().contains("Hello");
        assertThat(textLiterals("bad.html", "<a title=\"Go\" th:text=\"#{x}\"></a>")).singleElement().asString().contains("title=\"Go\"");
        assertThat(textLiterals("bad.html", "<input placeholder=\"Name\" aria-label=\"Name\">")).hasSize(2);
        assertThat(textLiterals("good.html", "<!DOCTYPE html><!-- A comment --><p th:text=\"#{x}\"></p><script>var a = 'text';</script><a th:title=\"#{y}\" title=\"\"></a>")).isEmpty();
    }

    @Test
    void everyPageTakesItsHeadItsNavigationAndItsFooterFromTheSharedFragments() throws IOException {
        // Issue #78: one layout for every page. A page that writes its own head or navigation drifts from the others.
        List<String> found = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            if (file.getFileName().toString().equals("fragments.html")) {
                continue;
            }
            String html = Files.readString(file);
            for (String needed : List.of("fragments :: pageHead(", "fragments :: nav(", "fragments :: footer")) {
                if (!html.contains(needed)) {
                    found.add(file + ": does not use " + needed);
                }
            }
        }
        assertThat(found).as("pages that do not use the shared layout").isEmpty();
    }

    @Test
    void theNavigationSitsBeforeMainAndMainCanBeSkippedTo() throws IOException {
        // Issue #303: the menu is a landmark of its own (not inside <main>), and the skip link needs an id to land on.
        List<String> found = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            String html = Files.readString(file);
            int main = html.indexOf("<main");
            if (main < 0) {
                continue;
            }
            if (!html.substring(main, html.indexOf('>', main)).contains("id=\"content\"")) {
                found.add(file + ": <main> has no id=\"content\"");
            }
            int nav = html.indexOf("fragments :: nav(");
            if (nav >= 0 && nav > main) {
                found.add(file + ": the navigation is inside <main>");
            }
        }
        assertThat(found).as("pages that break the layout shell").isEmpty();
    }

    /** The one script tag a page may hold (issue #306): in the head fragment only, from the app itself. */
    private static final String THE_TAG = "<script th:src=\"@{/app.js}\" defer></script>";

    /**
     * What a template may hold about script (issue #306): the one local script tag in {@code fragments.html} and nothing else: no inline
     * script, no event-handler attribute ({@code onclick}, {@code th:onclick}), no {@code javascript:} address. Comments are not looked at.
     */
    static List<String> scriptProblems(String file, String template) {
        String html = template.replaceAll("(?s)<!--.*?-->", "");
        List<String> found = new ArrayList<>();
        String rest = html;
        if (file.equals("fragments.html")) {
            if (!html.contains(THE_TAG)) {
                found.add(file + ": the local script tag is missing: " + THE_TAG);
            }
            rest = html.replaceFirst(Pattern.quote(THE_TAG), "");
        }
        if (rest.toLowerCase().contains("<script")) {
            found.add(file + ": holds a script (only " + THE_TAG + " in fragments.html is allowed)");
        }
        if (Pattern.compile("(?i)\\s(th:)?on[a-z]+\\s*=|th:attr=\"[^\"]*\\bon[a-z]+\\s*=").matcher(rest).find()) {
            found.add(file + ": holds an event-handler attribute (on...=)");
        }
        if (rest.toLowerCase().contains("javascript:")) {
            found.add(file + ": holds a javascript: address");
        }
        return found;
    }

    /**
     * What the policy of the header refuses (issue #371): a {@code style} attribute or element, a {@code <base>}, and anything loaded from another host
     * ({@code http:} or {@code //} addresses, a {@code data:} address). A template that holds one would be blocked by the browser, so it is refused here first.
     * Comments are not looked at.
     */
    static List<String> policyProblems(String file, String template) {
        String html = template.replaceAll("(?s)<!--.*?-->", "");
        List<String> found = new ArrayList<>();
        if (Pattern.compile("(?i)<style\\b|\\s(th:)?style\\s*=|th:attr=\"[^\"]*\\bstyle\\s*=").matcher(html).find()) {
            found.add(file + ": holds a style element or attribute (style-src 'self')");
        }
        if (Pattern.compile("(?i)<base\\b").matcher(html).find()) {
            found.add(file + ": holds a <base> (base-uri 'none')");
        }
        if (Pattern.compile("(?i)\\s(src|href|action|th:src|th:href)\\s*=\\s*\"(https?:|//|data:)").matcher(html).find()) {
            found.add(file + ": loads something from another host or a data: address (default-src 'self')");
        }
        return found;
    }

    /** The stylesheet and the script load nothing from elsewhere and the script sets no style (issue #371). */
    static List<String> staticPolicyProblems(String file, String content) {
        List<String> found = new ArrayList<>();
        if (file.endsWith(".css") && Pattern.compile("(?i)@import|url\\(\\s*['\"]?(https?:|//|data:)").matcher(content).find()) {
            found.add(file + ": loads a stylesheet, font or image from another host or a data: address");
        }
        if (file.endsWith(".js") && Pattern.compile("\\.style\\b|cssText|setAttribute\\(\\s*[\"']style[\"']|insertRule|adoptedStyleSheets").matcher(content).find()) {
            found.add(file + ": sets a style (style-src 'self' refuses it)");
        }
        return found;
    }

    @Test
    void noTemplateOrStaticFileNeedsWhatTheContentSecurityPolicyRefuses() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            found.addAll(policyProblems(file.getFileName().toString(), Files.readString(file)));
        }
        for (Path file : files(STATIC)) {
            found.addAll(staticPolicyProblems(file.getFileName().toString(), Files.readString(file)));
        }
        assertThat(found).as("things the browser would block").isEmpty();
        assertThat(policyProblems("page.html", "<p style=\"color: red\">x</p>")).isNotEmpty();
        assertThat(policyProblems("page.html", "<p th:style=\"x\">x</p>")).isNotEmpty();
        assertThat(policyProblems("page.html", "<style>p { color: red }</style>")).isNotEmpty();
        assertThat(policyProblems("page.html", "<base href=\"/\">")).isNotEmpty();
        assertThat(policyProblems("page.html", "<link rel=\"stylesheet\" href=\"https://example.com/a.css\">")).isNotEmpty();
        assertThat(policyProblems("page.html", "<img src=\"data:image/png;base64,AA\">")).isNotEmpty();
        assertThat(staticPolicyProblems("app.css", "@import url(\"https://example.com/a.css\");")).isNotEmpty();
        assertThat(staticPolicyProblems("app.css", "a { background: url(data:image/png;base64,AA) }")).isNotEmpty();
        assertThat(staticPolicyProblems("app.js", "el.style.width = '1px';")).isNotEmpty();
        assertThat(policyProblems("page.html", "<!-- <p style=\"x\"> --><p th:text=\"x\"></p><link rel=\"stylesheet\" th:href=\"@{/app.css}\">")).isEmpty();
        assertThat(staticPolicyProblems("app.css", ".a { color: red; } /* lifestyle */")).isEmpty();
    }

    /** The local script may not reach out: hard rule 7 applied to {@code app.js}. */
    static List<String> scriptReachesOut(String file, String script) {
        List<String> found = new ArrayList<>();
        for (String call : List.of("fetch(", "XMLHttpRequest", "WebSocket", "EventSource", "sendBeacon", "import(", "eval(", "new Function")) {
            if (script.contains(call)) {
                found.add(file + ": the script holds " + call);
            }
        }
        return found;
    }

    @Test
    void noTemplateHoldsAScriptExceptTheOneLocalTagAndFragmentsHoldExactlyOneNav() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            found.addAll(scriptProblems(file.getFileName().toString(), Files.readString(file)));
        }
        assertThat(found).as("scripts in templates").isEmpty();
        String fragments = Files.readString(TEMPLATES.resolve("fragments.html"));
        assertThat(fragments.split("<nav\\b", -1).length - 1).as("<nav> elements in fragments.html").isEqualTo(1);
    }

    @Test
    void theScriptGuardRefusesWhatItIsMeantToRefuse() {
        assertThat(scriptProblems("page.html", "<script>alert(1)</script>")).isNotEmpty();
        assertThat(scriptProblems("page.html", THE_TAG)).as("the tag outside fragments.html").isNotEmpty();
        assertThat(scriptProblems("fragments.html", THE_TAG + THE_TAG)).as("a second tag").isNotEmpty();
        assertThat(scriptProblems("fragments.html", "<p>none</p>")).as("the tag is missing").isNotEmpty();
        assertThat(scriptProblems("page.html", "<button onclick=\"go()\">x</button>")).isNotEmpty();
        assertThat(scriptProblems("page.html", "<a th:onclick=\"x\">x</a>")).isNotEmpty();
        assertThat(scriptProblems("page.html", "<a th:if=\"${n > 1}\" onclick=\"x\">x</a>")).as("a > inside an attribute").isNotEmpty();
        assertThat(scriptProblems("page.html", "<a th:attr=\"onclick='x'\">x</a>")).isNotEmpty();
        assertThat(scriptProblems("page.html", "<a href=\"javascript:void(0)\">x</a>")).isNotEmpty();
        assertThat(scriptProblems("page.html", "<a href=\"javascript:void(0)\">x</a>").getFirst()).startsWith("page.html");
    }

    @Test
    void theScriptGuardAcceptsTheTagAndIgnoresCommentsAndLookAlikes() {
        assertThat(scriptProblems("fragments.html", "<head>" + THE_TAG + "</head>")).isEmpty();
        assertThat(scriptProblems("page.html", "<!-- <a onclick=\"x\"> --><p data-online=\"1\" th:text=\"x\"></p>")).isEmpty();
    }

    /** The script moves things with attributes the server named, never with a style (issue #370): no inline style anywhere, hard rule of the look. */
    static List<String> scriptSetsStyle(String file, String script) {
        List<String> found = new ArrayList<>();
        for (String call : List.of(".style", "cssText", "setAttribute(\"style\"", "setAttribute('style'", "insertAdjacentHTML", "innerHTML")) {
            if (script.contains(call)) {
                found.add(file + ": the script holds " + call);
            }
        }
        return found;
    }

    @Test
    void theLocalScriptSetsNoStyleAndWritesNoMarkup() throws IOException {
        assertThat(scriptSetsStyle("app.js", Files.readString(STATIC.resolve("app.js")))).isEmpty();
        assertThat(scriptSetsStyle("app.js", "line.style.left = 'x'")).as("the guard itself").isNotEmpty();
        assertThat(scriptSetsStyle("app.js", "line.setAttribute('x1', x)")).isEmpty();
    }

    @Test
    void theLocalScriptIsOneFileThatReachesNothing() throws IOException {
        String script = Files.readString(STATIC.resolve("app.js"));
        assertThat(scriptReachesOut("app.js", script)).isEmpty();
        assertThat(scriptReachesOut("app.js", "fetch('/x')")).as("the guard itself").isNotEmpty();
    }

    /** Every page writes the owner's theme on its html element (issue #305), so the stylesheet can apply it without script. */
    @Test
    void everyTemplateWritesTheThemeOnItsHtmlElement() throws IOException {
        List<String> missing = new ArrayList<>();
        try (Stream<Path> templates = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path template : templates.filter(p -> p.toString().endsWith(".html")).sorted().toList()) {
                String html = Files.readString(template);
                int start = html.indexOf("<html");
                String tag = start < 0 ? "" : html.substring(start, html.indexOf('>', start) + 1);
                if (!tag.contains("themeValue=${@theme.value()}") || !tag.contains("th:data-theme=\"${themeValue}\"")) {
                    missing.add(template.getFileName().toString());
                }
            }
        }
        assertThat(missing).as("templates whose <html> tag does not write data-theme from ${@theme.value()}").isEmpty();
    }

    @Test
    void theStylesheetKeepsItsDarkModeAndTabularFigures() throws IOException {
        String css = Files.readString(STATIC.resolve("app.css"));
        assertThat(css).contains("prefers-color-scheme: dark").contains("font-variant-numeric: tabular-nums");
    }

    @Test
    void textIsOnlyCutOffByTheCssOfAnOpener() throws IOException {
        String css = Files.readString(STATIC.resolve("app.css"));
        Matcher rule = Pattern.compile("([^{}]+)\\{([^{}]*)\\}").matcher(css.replaceAll("(?s)/\\*.*?\\*/", ""));
        List<String> found = new ArrayList<>();
        while (rule.find()) {
            // The transactions list cuts a row's text to one line (issue #726): the whole is in the element's title and on the transaction page.
            if ((rule.group(2).contains("text-overflow") || rule.group(2).contains("line-clamp")) && !rule.group(1).contains(".clip")
                    && !rule.group(1).contains(".transactions-table")) {
                found.add(rule.group(1).strip());
            }
        }
        assertThat(found).as("rules that cut text off without a details.clip opener (issue #109)").isEmpty();
    }

    @Test
    void everyMessageKeyUsedInATemplateExists() throws IOException {
        Properties messages = new Properties();
        try (var in = Files.newBufferedReader(MAIN.resolve("resources/messages.properties"))) {
            messages.load(in);
        }
        Pattern key = Pattern.compile("#\\{([A-Za-z0-9_.-]+)");
        List<String> missing = new ArrayList<>();
        for (Path file : files(TEMPLATES)) {
            Matcher matcher = key.matcher(Files.readString(file));
            while (matcher.find()) {
                if (!messages.containsKey(matcher.group(1))) {
                    missing.add(file + ": " + matcher.group(1));
                }
            }
        }
        assertThat(missing).isEmpty();
    }

    @Test
    void outsideFinancesOutboundNoClassOpensANetworkConnection() throws IOException {
        Pattern network = Pattern.compile(
                "java\\.net\\.http|java\\.net\\.(Socket|ServerSocket|URL|URLConnection|HttpURLConnection|DatagramSocket)\\b"
                        + "|javax\\.net\\.|\\b(HttpClient|RestTemplate|RestClient|WebClient|HttpURLConnection|SocketChannel)\\b"
                        + "|java\\.net\\.\\*|\\bInetSocketAddress\\b|\\bProcessBuilder\\b|Runtime\\.getRuntime\\(\\)\\.exec"
                        + "|\\.openConnection\\(|\\.openStream\\(|new\\s+Socket\\(|new\\s+URL\\(");
        Path outbound = MAIN.resolve("java/finances/outbound");
        List<String> found = new ArrayList<>();
        for (Path file : files(MAIN.resolve("java"))) {
            if (file.startsWith(outbound) || !file.toString().endsWith(".java")) {
                continue;
            }
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (network.matcher(lines.get(i)).find()) {
                    found.add(file + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        assertThat(found).as("network access belongs in finances.outbound (hard rule 7)").isEmpty();
    }

    @Test
    void theBackupCodeNeverLogsAndOnlyTheCommandLinePrints() throws IOException {
        // Issue #12, hard rule 11: a backup is the owner's complete financial data. The service and the
        // controller that streams it have no logger and print nothing; only BackupCommand writes to the
        // terminal, and only counts and versions.
        Pattern output = Pattern.compile("\\bLogger\\b|LoggerFactory|System\\.(out|err)|printStackTrace|@Slf4j");
        List<String> found = new ArrayList<>();
        List<Path> code = new ArrayList<>(files(MAIN.resolve("java/finances/backup")));
        code.add(MAIN.resolve("java/finances/web/SettingsController.java"));
        for (Path file : code) {
            if (file.getFileName().toString().equals("BackupCommand.java")) {
                continue;
            }
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (output.matcher(lines.get(i)).find()) {
                    found.add(file + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        assertThat(found).as("no logging or printing in the backup code").isEmpty();
    }

    @Test
    void noCodeCanStartAPaymentOrAskForAPaymentScope() throws IOException {
        // Issue #10, hard rule 6: the app is read only. No string in the main code names a payment endpoint or
        // field, and the pages show no bank logo (hard rule 7: nothing is loaded from another host).
        Pattern payment = Pattern.compile("\"[^\"]*(?:payment|pisp)[^\"]*\"", Pattern.CASE_INSENSITIVE);
        List<String> found = new ArrayList<>();
        for (Path file : files(MAIN.resolve("java"))) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (payment.matcher(lines.get(i)).find()) {
                    found.add(file + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        for (Path file : files(TEMPLATES)) {
            if (Files.readString(file).toLowerCase(java.util.Locale.ROOT).contains("<img")) {
                found.add(file + ": an image tag (bank logos are on another host)");
            }
        }
        assertThat(found).as("no payment code, no image from another host").isEmpty();
    }

    @Test
    void theBankCodeNeverPassesAnExceptionToALoggerOrPrints() throws IOException {
        // Issue #10, hard rule 11: an exception from the network or the database can quote an address, a name or
        // a value. The sync, link and outbound code log counts and the exception's class name only.
        Pattern output = Pattern.compile("System\\.(out|err)|printStackTrace|\\bLOG\\.\\w+\\([^;]*,\\s*(e|ex|exception|cause)\\s*\\)");
        List<String> found = new ArrayList<>();
        List<Path> code = new ArrayList<>(files(MAIN.resolve("java/finances/sync")));
        code.addAll(files(MAIN.resolve("java/finances/outbound")));
        code.add(MAIN.resolve("java/finances/web/BankController.java"));
        code.add(MAIN.resolve("java/finances/web/BankViews.java"));
        code.add(MAIN.resolve("java/finances/web/AfterTaxViews.java"));
        code.add(MAIN.resolve("java/finances/web/PrivateExpensesViews.java"));
        code.add(MAIN.resolve("java/finances/web/BusinessFixedCostsViews.java"));
        for (Path file : code) {
            if (!file.toString().endsWith(".java")) {
                continue;
            }
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (output.matcher(lines.get(i)).find()) {
                    found.add(file + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        assertThat(found).as("no exception object in a log call, no printing").isEmpty();
    }

    @Test
    void noFileHoldsAFixedDataFolderOutsideTheBuild() throws IOException {
        Pattern fixed = Pattern.compile("finances\\.data-dir\\s*[=:]\\s*\\S");
        List<String> found = new ArrayList<>();
        for (Path root : List.of(MAIN.resolve("resources"), Path.of("src/test/resources"))) {
            for (Path file : files(root)) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (fixed.matcher(lines.get(i)).find()) {
                        found.add(file + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(found).as("the data folder has no default; tests use a temporary one").isEmpty();
    }

    @Test
    void theReleaseWorkflowKeepsItsPromises() throws IOException {
        // Issue #4: a release is built on GitHub's runners only, never for a pull request, with
        // the least permission, and with the two public asset names (AGENTS.md hard rule 4).
        String workflow = Files.readString(Path.of(".github/workflows/release.yml"))
                .lines().filter(line -> !line.strip().startsWith("#")).reduce("", (a, b) -> a + b + "\n");
        assertThat(workflow).doesNotContain("RUNS_ON").doesNotContain("pull_request:").doesNotContain("pull_request_target").doesNotContain("self-hosted");
        assertThat(workflow).contains("workflow_run").contains("workflow_run.event == 'push'");
        assertThat(workflow).contains("finances-dashboard.jar").contains("finances-dashboard.jar.sha256");
        assertThat(workflow).contains("permissions: {}").contains("contents: write");
        assertThat(workflow.split("contents: write", -1)).as("contents: write on the release job only").hasSize(2);
        assertThat(workflow).doesNotContain("pull-requests: write").doesNotContain("write-all");
    }

    @Test
    void aPullRequestWithManyChangedFilesCountsAsRisky() throws IOException {
        // Issue #473: the files API lists at most 3000 files, so auto-merge and the review's skip step
        // must not trust the list of a PR that changes that many or more.
        for (String name : List.of("auto-merge.yml", "claude-review.yml")) {
            String workflow = Files.readString(Path.of(".github/workflows/" + name))
                    .lines().filter(line -> !line.strip().startsWith("#")).reduce("", (a, b) -> a + b + "\n");
            assertThat(workflow).as(name).contains(".changed_files").contains("changed >= 3000");
        }
    }

    @Test
    void theReviewWorkflowKeepsTheRiskCheckerGate() throws IOException {
        // Issue #395 (decisions 360, 401): the post step refuses a review of risky files that has no
        // "risk-checker:" line, and decides it from the gather step's count, before it posts anything.
        String workflow = Files.readString(Path.of(".github/workflows/claude-review.yml"))
                .lines().filter(line -> !line.strip().startsWith("#")).reduce("", (a, b) -> a + b + "\n");
        int post = workflow.indexOf("- name: Post the review and set the labels");
        assertThat(post).as("the post step").isGreaterThan(0);
        String step = workflow.substring(post);
        int gate = step.indexOf("grep -q '^risk-checker:' \"$dir/review.md\"");
        int posted = step.indexOf("pulls/$PR/reviews");
        assertThat(gate).as("the risk-checker: gate in the post step").isGreaterThan(0);
        assertThat(posted).as("the review is posted").isGreaterThan(0);
        assertThat(gate).as("the gate comes before the post").isLessThan(posted);
        assertThat(step.substring(Math.max(0, gate - 60), gate)).contains("RISKY_COUNT:-}\" != 0");
        assertThat(step.substring(gate, posted)).as("a missing line stops the step").contains("exit 1");
        assertThat(step).contains("RISKY_COUNT: ${{ steps.gather.outputs.risky_count }}");
    }

    @Test
    void deployFilesAndTheInstallGuideHoldOnlyPlaceholders() throws IOException {
        // Issue #5, hard rule 1: templates only, no real installation's home path, host or address.
        Pattern homePath = Pattern.compile("/home/|/Users/|/root\\b|[A-Za-z]:\\\\Users");
        Pattern address = Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b");
        Pattern url = Pattern.compile("https?://([^/\\s\"'`):]+)", Pattern.CASE_INSENSITIVE);
        Pattern tailnet = Pattern.compile("[A-Za-z0-9-]\\.(ts\\.net|local|lan|home)\\b", Pattern.CASE_INSENSITIVE);
        Set<String> allowedHosts = Set.of("api.github.com", "github.com", "localhost", "127.0.0.1", "example.com",
                "tailscale.com", "systemd.io", "<host>");
        List<Path> all = new ArrayList<>(files(Path.of("deploy")));
        all.add(Path.of("docs/install.md"));
        all.add(Path.of("scripts/dev/test-update.sh"));
        List<String> found = new ArrayList<>();
        for (Path file : all) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String where = file + ":" + (i + 1) + ": " + line.strip();
                if (homePath.matcher(line).find() || tailnet.matcher(line).find()) {
                    found.add(where);
                }
                Matcher ip = address.matcher(line);
                while (ip.find()) {
                    if (!ip.group().equals("127.0.0.1")) {
                        found.add(where);
                    }
                }
                Matcher host = url.matcher(line);
                while (host.find()) {
                    if (!allowedHosts.contains(host.group(1).toLowerCase())) {
                        found.add(where);
                    }
                }
            }
        }
        assertThat(found).as("an absolute home path, a real host or an address in deploy/ or docs/install.md").isEmpty();
    }

    @Test
    void noIssueTemplateAddsALabelThatStartsWork() throws IOException {
        // The repository is public: a template label is applied for anyone who files an issue, and
        // idea, spec or local start an agent session (docs/automation.md). Only the owner labels.
        // Both YAML forms count: labels: ["idea"] and labels: followed by "- idea" lines.
        Pattern labels = Pattern.compile("(?m)^labels:(.*(?:\\n[ \\t]+-.*)*)");
        Pattern startLabel = Pattern.compile("(?<![\\w-])(idea|spec|local)(?![\\w-])");
        List<String> found = new ArrayList<>();
        for (Path file : files(Path.of(".github/ISSUE_TEMPLATE"))) {
            Matcher value = labels.matcher(Files.readString(file));
            while (value.find()) {
                if (startLabel.matcher(value.group(1)).find()) {
                    found.add(file.toString());
                }
            }
        }
        assertThat(found).as("issue templates that start an agent session for whoever files them").isEmpty();
    }
}
