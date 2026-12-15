package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.BalanceEntry;
import finances.accounts.DebtKind;
import finances.accounts.DebtLender;
import finances.accounts.DebtLink;
import finances.accounts.DebtProposal;
import finances.accounts.DebtTerms;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * What the page of a debt shows once payments are linked (issue #287), against the hand calculation of
 * {@code docs/decisions/287-debt-links.md}: 10,000.00 owed on 2026-01-31, 6.000%, 200.00 a month, today 2026-05-04.
 */
class DebtViewsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 4);
    private static final Instant AT = Instant.parse("2026-05-04T10:00:00Z");
    private static final List<DebtTerms> TERMS = List.of(new DebtTerms(1, 1, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"), AT));

    private static BalanceEntry balance(String amount, String day) {
        return new BalanceEntry(1, 1, Money.parse(amount), LocalDate.parse(day), AT);
    }

    private static DebtLink link(long id, String day, String amount) {
        return new DebtLink(id, 1, LocalDate.parse(day), "Private current", Money.parse(amount), AT);
    }

    private static DebtViews page(List<BalanceEntry> days, List<DebtProposal> proposals, List<DebtLink> links) {
        return DebtViews.of(DebtKind.GENERAL, TERMS, days, TODAY, null, proposals, links);
    }

    private static DebtViews.Line line(DebtViews views, String key) {
        return views.lines().stream().filter(l -> l.key().equals(key)).findFirst().orElseThrow(() -> new AssertionError("no line " + key));
    }

    @Test
    void theBalanceForTodayIsASecondLineRightUnderTheLendersBalanceAndCarriesItsStaleMark() {
        DebtViews views = page(List.of(balance("10000.00", "2026-01-31")), List.of(),
                List.of(link(1, "2026-05-03", "190.00"), link(2, "2026-03-02", "210.00")));

        assertThat(views.lines().get(0).key()).isEqualTo("debt.owed");
        assertThat(views.lines().get(1).key()).isEqualTo("debt.calculated");
        DebtViews.Line calculated = views.lines().get(1);
        assertThat(calculated.a()).isEqualTo(Money.parse("9347.70").format());
        assertThat(calculated.b()).isEqualTo("31 January 2026");
        assertThat(calculated.c()).isEqualTo("3 May 2026");
        assertThat(calculated.aged()).as("stale exactly when the lender's balance is").isTrue();
        assertThat(line(views, "debt.owed").a()).as("the lender's balance is untouched").isEqualTo(Money.parse("10000.00").format());
    }

    @Test
    void theInterestFollowsTheLinkedPaymentsAndTheMonthWithoutOneIsNamed() {
        DebtViews views = page(List.of(balance("10000.00", "2026-01-31")), List.of(),
                List.of(link(1, "2026-05-03", "190.00"), link(2, "2026-03-02", "210.00")));

        assertThat(line(views, "debt.interest.yearFrom").b()).isEqualTo(Money.parse("147.70").format());
        assertThat(line(views, "debt.assumed").a()).isEqualTo("April 2026");
        assertThat(views.lines().getLast().key()).isEqualTo("debt.interest.noteLinked");
    }

    @Test
    void withoutLinksEveryLineIsAsBeforeAndTheOldNoteStays() {
        DebtViews views = page(List.of(balance("10000.00", "2026-01-31")), List.of(), List.of());

        assertThat(views.lines()).extracting(DebtViews.Line::key).doesNotContain("debt.calculated", "debt.calculated.none", "debt.assumed");
        assertThat(line(views, "debt.interest.yearFrom").b()).isEqualTo(Money.parse("147.75").format());
        assertThat(views.lines().getLast().key()).isEqualTo("debt.interest.note");
    }

    @Test
    void aLinkBeforeTheNewestBalanceLeavesNoBalanceForTodayAndSaysSo() {
        DebtViews views = page(List.of(balance("10000.00", "2026-01-31"), balance("9700.00", "2026-04-15")), List.of(), List.of(link(1, "2026-03-02", "210.00")));

        assertThat(line(views, "debt.calculated.none").a()).isEqualTo("15 April 2026");
        assertThat(line(views, "debt.calculated.none").aged()).isFalse();
    }

    @Test
    void aMidMonthLenderBalanceRestartsTheCalculationAndTheDifferenceFollowsTheLinks() {
        DebtViews views = page(List.of(balance("10000.00", "2026-01-31"), balance("9700.00", "2026-03-15")), List.of(),
                List.of(link(1, "2026-05-03", "190.00"), link(2, "2026-03-02", "210.00")));

        assertThat(line(views, "debt.calculated").a()).isEqualTo(Money.parse("9407.24").format());
        assertThat(line(views, "debt.interest.yearFrom").b()).isEqualTo(Money.parse("147.24").format());
        assertThat(line(views, "debt.difference").a()).isEqualTo("−" + Money.parse("150.00").format());
    }

    @Test
    void theSuggestionsAreCappedAndTheRestIsACountAndTheLenderIsShownBack() {
        List<DebtProposal> many = new java.util.ArrayList<>();
        for (int i = 0; i < 15; i++) {
            many.add(new DebtProposal(100 + i, LocalDate.of(2026, 3, 1).plusDays(i), "Private current", Money.parse("200.00")));
        }
        DebtViews views = DebtViews.of(DebtKind.GENERAL, TERMS, List.of(balance("10000.00", "2026-01-31")), TODAY,
                new DebtLender(1, "Example Bank", null, AT), many, List.of());

        assertThat(views.proposals()).hasSize(12);
        assertThat(views.olderProposals()).isEqualTo(3);
        assertThat(views.lender().name()).isEqualTo("Example Bank");
        assertThat(views.lender().iban()).isEmpty();
        assertThat(views.lender().set()).isTrue();
    }

    @Test
    void onlyTheNewestTwelveAssumedMonthsAreNamedAndTheRestIsACount() {
        List<DebtTerms> long_ = List.of(new DebtTerms(1, 1, LocalDate.of(2020, 1, 1), 0, Money.parse("10.00"), AT));
        DebtViews views = DebtViews.of(DebtKind.GENERAL, long_, List.of(balance("10000.00", "2020-01-31")), TODAY, null, List.of(),
                List.of(link(1, "2020-03-02", "10.00")));

        DebtViews.Line assumed = line(views, "debt.assumedMore");
        assertThat(assumed.b()).isEqualTo(Integer.toString(assumedCount() - 12));
        assertThat(assumed.a().split(", ")).hasSize(12).endsWith("April 2026");
    }

    private static int assumedCount() {
        // 2020-04 through 2026-04: 6 years of months and the 13 of 2020-04..2021-04 counted once: (2026-04) - (2020-04) + 1 months
        return 6 * 12 + 1;
    }
}
