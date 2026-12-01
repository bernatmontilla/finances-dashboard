package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/**
 * The shared folding fragments (issue #304), rendered by the application's own template engine through a template that only exists in
 * test scope (no page uses them yet). Fictional data only.
 */
@SpringBootTest
class FoldingFragmentsTest {

    private static final Path DATA = createTempDataFolder();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-folding");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @Autowired
    TemplateEngine engine;

    private String render() {
        return engine.process("fragment-check", new Context(Locale.ENGLISH));
    }

    @Test
    void detailsIsAFoldWithADefaultLabelAndTheGivenBody() {
        String page = render();

        assertThat(page).containsPattern("<details class=\"details\">\\s*<summary>Details</summary>\\s*<p id=\"body\">Folded body text</p>\\s*</details>");
    }

    @Test
    void detailsTakesItsLabelFromAMessageKey() {
        assertThat(render()).containsPattern("<details class=\"details\">\\s*<summary>Transactions</summary>");
    }

    @Test
    void helpIsAQuestionMarkWithAVisuallyHiddenNameAndTheTextInside() {
        String page = render();

        assertThat(page).containsPattern("<details class=\"help\">\\s*<summary><span aria-hidden=\"true\">\\?</span>"
                + "<span class=\"visually-hidden\">About Details</span></summary>\\s*<p>\\(today\\)</p>\\s*</details>");
    }
}
