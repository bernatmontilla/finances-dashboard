package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionStatus;
import finances.categories.Split;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The in and out amounts of the category rows read as {@link AmountText#signed} says (issue #823), without the web layer. Fictional data only. */
class CategoryViewsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);

    private static Transaction transaction(long cents) {
        return new Transaction(1L, 1L, "Example Current", TODAY.minusDays(1), null, Money.eur(cents), "Corner Grocery", "NL10SHOP0000000101",
                "Weekly shop", TransactionStatus.BOOKED, Source.MANUAL, null, Instant.parse("2026-12-14T10:00:00Z"), Instant.parse("2026-12-14T10:00:00Z"),
                false, null, null, null, null);
    }

    private static CategoryViews.InboxRow inbox(long cents) {
        return CategoryViews.inboxRow(transaction(cents), List.of(), Scope.PRIVATE, null, List.of(), 1, TODAY);
    }

    @Test
    void anInboxRowShowsMoneyOutWithAMinusAndMoneyInWithAPlus() {
        assertThat(inbox(-43_21).amount()).isEqualTo("− €43.21");
        assertThat(inbox(-43_21).incoming()).isFalse();
        assertThat(inbox(12_50).amount()).isEqualTo("+ €12.50");
        assertThat(inbox(12_50).incoming()).isTrue();
    }

    @Test
    void zeroHasNoSignAndIsNotIncoming() {
        assertThat(inbox(0).amount()).isEqualTo("€0.00");
        assertThat(inbox(0).incoming()).isFalse();
    }

    @Test
    void anAcceptRowShowsItsAmountSigned() {
        finances.categories.Suggestions.Suggestion suggestion = new finances.categories.Suggestions.Suggestion(7L, "Groceries", null, null);

        assertThat(CategoryViews.acceptRow(transaction(-43_21), suggestion, TODAY).amount()).isEqualTo("− €43.21");
        assertThat(CategoryViews.acceptRow(transaction(12_50), suggestion, TODAY).amount()).isEqualTo("+ €12.50");
        assertThat(CategoryViews.acceptRow(transaction(0), suggestion, TODAY).amount()).isEqualTo("€0.00");
    }

    @Test
    void thePartsOfASplitCarryTheSignOfTheirAmount() {
        Split split = new Split(1L, -17_34, -17_34,
                List.of(new Split.Part(1L, 1, -12_34, 7L, "Groceries", false, null), new Split.Part(2L, 2, 5_00, 8L, "Refunds", false, null)), List.of(),
                List.of(new Split.NoCategoryPart(3L, 1, -1_00, null)));

        CategoryViews.SplitView view = CategoryViews.splitView(split, List.of());

        assertThat(view.parts()).extracting(CategoryViews.PartView::amount).containsExactly("− €12.34", "+ €5.00");
        assertThat(view.parts()).extracting(CategoryViews.PartView::incoming).containsExactly(false, true);
        assertThat(view.noCategory()).extracting(CategoryViews.NoCategoryPartView::amount).containsExactly("− €1.00");
        assertThat(view.madeFor()).as("a figure of the split, not the amount of a part").isEqualTo(Money.eur(-17_34).format());
    }
}
