package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AsOfBasis;
import finances.accounts.BalanceEntry;
import finances.accounts.BankBalanceInfo;
import finances.money.Money;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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

    // ----- the balance with its age badge (issue #304, decision 78)

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 26);
    private static final Instant FETCHED = Instant.parse("2026-11-26T12:00:00Z");

    private String balance(BankBalanceInfo bank) {
        BalanceEntry entry = new BalanceEntry(1, 1, Money.eur(123456), TODAY, FETCHED);
        Context context = new Context(Locale.ENGLISH);
        context.setVariable("view", AccountViews.balance(entry, TODAY, bank, ZoneOffset.UTC));
        return engine.process("balance-check", context);
    }

    @Test
    void aBalanceShowsItsAgeAsABadgeWithTheDateInTheTitleAndInsideIt() {
        String page = balance(null);

        assertThat(page).containsPattern("<details data-badge=\"age\"\\s+class=\"age muted\"\\s+title=\"as of 26 November 2026\">\\s*<summary>today</summary>"
                + "\\s*<span>\\(today\\)</span>\\s*<span>as of 26 November 2026</span>");
    }

    @Test
    void theNoteThatChangesWhatTheAmountMeansStaysOutsideTheBadgeNextToTheAmount() {
        String page = balance(new BankBalanceInfo(Money.eur(123456), TODAY, "ITAV", FETCHED, AsOfBasis.FETCHED));

        int amount = page.indexOf("€1,234.56");
        int note = page.indexOf("type ITAV");
        int badge = page.indexOf("<details");
        assertThat(amount).isPositive();
        assertThat(note).as("the type note is on the page").isGreaterThan(amount);
        assertThat(note).as("and before the badge, outside its details").isLessThan(badge);
    }

    @Test
    void aFetchedTimeIsMarkedOnTheBadgeWithItsNoteInTheTitleAndInsideIt() {
        String page = balance(new BankBalanceInfo(Money.eur(123456), TODAY, "CLBD", FETCHED, AsOfBasis.FETCHED));

        assertThat(page).containsPattern("class=\"age muted fetched\"").containsPattern("title=\"as of 26 November 2026, [^\"]+\"").containsPattern("<summary>today</summary>");
        int open = page.indexOf("</summary>");
        assertThat(page.substring(open, page.indexOf("</details>", open))).as("the note opens with the badge").contains("fetched");
    }
}
