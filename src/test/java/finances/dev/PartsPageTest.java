package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import finances.web.DemoPartsViews;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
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
 * The parts page of the demo (issue #722), rendered by the application's own template engine like {@code FoldingFragmentsTest}: every part of the new look
 * appears at least once, the page has the structure a screen reader needs, and it holds no text of its own (every text is in {@code messages.properties}).
 * Fictional data only.
 */
@SpringBootTest
class PartsPageTest {

    private static final Path DATA = createTempDataFolder();
    private static final Path TEMPLATE = Path.of("src/test/resources/templates/parts.html");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-parts");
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

    @Autowired
    org.springframework.context.ApplicationContext context;

    private String render() {
        LocalDate today = LocalDate.of(2026, 12, 14);
        Context context = new Context(Locale.ENGLISH);
        context.setVariable("balance", DemoPartsViews.balance(today, 0));
        context.setVariable("staleBalance", DemoPartsViews.balance(today, 90));
        context.setVariable("stale", DemoPartsViews.stale(90));
        return engine.process("parts", context);
    }

    @Test
    void everyPartOfTheNewLookAppearsAtLeastOnce() {
        String page = render();

        for (String part : List.of("class=\"headline-block\"", "class=\"filled\"", "class=\"outlined\"", "class=\"destructive\"", "class=\"card\"", "class=\"tabs\"",
                "class=\"decision-card\"", "class=\"need-card\"", "class=\"date-row\"", "class=\"date-tile\"", "class=\"date-paid\"", "class=\"table\"", "class=\"tag\"",
                "class=\"tag warn\"", "class=\"progress\"", "class=\"field\"", "class=\"choices\"", "data-badge=\"age\"", "class=\"stale\"")) {
            assertThat(page).as("the parts page shows " + part).contains(part);
        }
        assertThat(page).contains("aria-current=\"page\"").contains("class=\"field-hint\"").contains("class=\"field-error\"");
    }

    @Test
    void theAgeLineIsQuietTextWithTheExactDateInItsTitle() {
        String page = render();

        assertThat(page).containsPattern("<summary>today</summary>").containsPattern("title=\"as of 14 December 2026\"")
                .containsPattern("<summary>12 weeks ago</summary>");
    }

    @Test
    void aStaleFigureReadsOutOfDate() {
        String page = render();

        assertThat(page).contains("\u26A0 out of date").doesNotContain("Stale").doesNotContain("\u26A0 Stale");
    }

    @Test
    void thePageHasTheStructureOfAnyOther() {
        assertThat(PageStructure.problems("parts", render())).isEmpty();
    }

    @Test
    void theRouteExistsOnlyWhenTheDemoSwitchesItOn() {
        assertThat(context.getBeanNamesForType(DemoPartsPage.class)).as("no test and no installation has the parts page").isEmpty();
        assertThat(DemoApplication.arguments(Path.of("demo"), "8080", "http://127.0.0.1:5", "http://127.0.0.1:1", "http://127.0.0.1:2", "http://127.0.0.1:3",
                "http://127.0.0.1:4")).contains("--finances.demo.parts=true");
    }

    @Test
    void theTemplateHoldsNoTextOfItsOwn() throws IOException {
        String source = Files.readString(TEMPLATE).replaceAll("(?s)<!--.*?-->", "");
        // Text between tags: only whitespace, and the one check mark that is a drawing, not a word.
        var text = Pattern.compile(">([^<>]+)<").matcher(source);
        while (text.find()) {
            String between = text.group(1).replace("&#10003;", "").strip();
            assertThat(between).as("text written in the template: " + text.group(1).strip()).isEmpty();
        }
    }
}
