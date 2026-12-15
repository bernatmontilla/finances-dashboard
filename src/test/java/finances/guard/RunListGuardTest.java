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
 * A failure text inside a run list ({@code ul.runs}, from #730 {@code table.runs-table}) (the bank sync runs and the fetches of every source) is a {@code strong.error}. The global {@code .error}
 * box has a border and a vertical margin, so at phone width it wrapped over two lines and its border cut through the neighbouring text of the row
 * (issue #673). Every such text carries {@code source-status}, the inline box that wraps without overlapping (issue #117).
 */
class RunListGuardTest {

    private static final List<Path> SETTINGS = List.of("settings-sources.html", "settings-notifications.html").stream()
            .map(name -> Path.of("src/main/resources/templates").resolve(name)).toList();
    private static final Pattern RUNS = Pattern.compile("<(?:ul class=\"list runs\"|table class=\"table runs-table\").*?</(?:ul|table)>", Pattern.DOTALL);
    private static final Pattern ERROR_TAG = Pattern.compile("<[a-z]+\\s[^>]*class=\"([^\"]*)\"[^>]*>");

    /** One entry per element with the {@code error} class in a runs list that lacks {@code source-status}. */
    static List<String> violations(String template) {
        List<String> found = new ArrayList<>();
        Matcher list = RUNS.matcher(template);
        while (list.find()) {
            int line = 1 + (int) template.substring(0, list.start()).chars().filter(c -> c == '\n').count();
            Matcher tag = ERROR_TAG.matcher(list.group());
            while (tag.find()) {
                List<String> classes = List.of(tag.group(1).split("\\s+"));
                if (classes.contains("error") && !classes.contains("source-status")) {
                    found.add("runs list at line " + line + ": " + tag.group().strip());
                }
            }
        }
        return found;
    }

    @Test
    void everyFailureTextInARunsListIsASourceStatus() throws IOException {
        for (Path file : SETTINGS) {
            assertThat(violations(Files.readString(file))).as("failure texts in a runs list of " + file.getFileName() + " without source-status").isEmpty();
        }
    }

    @Test
    void theGuardRefusesAFailureTextWithoutIt() {
        String bad = "<ul class=\"list runs\"><li><strong th:unless=\"${x}\" class=\"error\" th:text=\"a\"></strong></li></ul>";
        String good = "<ul class=\"list runs\"><li><strong class=\"error source-status\"></strong></li></ul>";
        assertThat(violations(bad)).hasSize(1);
        assertThat(violations(good)).isEmpty();
        assertThat(violations("<table class=\"table runs-table\"><tr><td><strong class=\"error\"></strong></td></tr></table>")).as("the tables of #730 too").hasSize(1);
    }
}
