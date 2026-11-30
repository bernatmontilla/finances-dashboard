package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.categories.CategoryException.Reason;
import finances.categories.SplitParts.Row;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What a split form posted becomes parts in integer cents, or a refusal with its own reason. No database, no web layer. */
class SplitPartsTest {

    private static Row row(String category, String amount) {
        return new Row(category, amount, "");
    }

    private static Reason refusedWith(long transactionCents, Row... rows) {
        try {
            SplitParts.build(transactionCents, List.of(rows));
        } catch (CategoryException e) {
            return e.reason();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void threePartsAreStoredAsNegativeCentsForAnOutgoingTransaction() {
        List<SplitParts.Part> parts = SplitParts.build(-10000, List.of(row("1", "60.00"), row("2", "30.00"), row("3", "10.00")));

        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(-6000L, -3000L, -1000L);
        assertThat(parts).extracting(SplitParts.Part::categoryId).containsExactly(1L, 2L, 3L);
    }

    @Test
    void anEmptyAmountOnTheLastUsedRowTakesTheRemainder() {
        List<SplitParts.Part> parts = SplitParts.build(-10000, List.of(row("1", "60.00"), row("2", "30,00"), row("3", ""), row("", "")));

        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(-6000L, -3000L, -1000L);
    }

    @Test
    void anIncomingTransactionGivesPositiveParts() {
        List<SplitParts.Part> parts = SplitParts.build(10000, List.of(row("1", "40.00"), row("2", "")));

        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(4000L, 6000L);
    }

    @Test
    void rowsWithNeitherCategoryNorAmountAreIgnoredAndTheNoteIsKeptStripped() {
        List<SplitParts.Part> parts = SplitParts.build(-1000,
                List.of(new Row("", "", "just a note"), new Row("1", "4.00", "  bread  "), row("", " "), new Row("2", "6.00", "")));

        assertThat(parts).hasSize(2);
        assertThat(parts.getFirst().note()).isEqualTo("bread");
        assertThat(parts.getLast().note()).isNull();
    }

    @Test
    void theSameCategoryMayAppearTwice() {
        List<SplitParts.Part> parts = SplitParts.build(-1000, List.of(row("1", "4.00"), row("1", "6.00")));

        assertThat(parts).extracting(SplitParts.Part::categoryId).containsExactly(1L, 1L);
    }

    @Test
    void tenPartsAreAllowed() {
        Row[] rows = new Row[10];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = row("1", "1.00");
        }

        assertThat(SplitParts.build(-1000, List.of(rows))).hasSize(10);
    }

    @Test
    void aRemainderOfZeroIsRefused() {
        assertThat(refusedWith(-10000, row("1", "60.00"), row("2", "40.00"), row("3", ""))).isEqualTo(Reason.SPLIT_REMAINDER_ZERO);
    }

    @Test
    void aRemainderBelowZeroIsRefused() {
        assertThat(refusedWith(-10000, row("1", "60.00"), row("2", "50.00"), row("3", ""))).isEqualTo(Reason.SPLIT_REMAINDER_NEGATIVE);
    }

    @Test
    void aPartOfZeroIsRefused() {
        assertThat(refusedWith(-10000, row("1", "100.00"), row("2", "0.00"))).isEqualTo(Reason.SPLIT_PART_ZERO);
    }

    @Test
    void onePartOnlyIsRefusedAndSoIsNoPart() {
        assertThat(refusedWith(-10000, row("1", "100.00"), row("", ""))).isEqualTo(Reason.SPLIT_TOO_FEW);
        assertThat(refusedWith(-10000, row("", ""), row("", ""))).isEqualTo(Reason.SPLIT_TOO_FEW);
    }

    @Test
    void elevenPartsAreRefused() {
        Row[] rows = new Row[11];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = row("1", "1.00");
        }

        assertThat(refusedWith(-1100, rows)).isEqualTo(Reason.SPLIT_TOO_MANY);
    }

    @Test
    void aTypedSignIsRefused() {
        assertThat(refusedWith(-10000, row("1", "-60.00"), row("2", "40.00"))).isEqualTo(Reason.SPLIT_NEGATIVE_AMOUNT);
        assertThat(refusedWith(10000, row("1", "60.00"), row("2", "+40.00"))).isEqualTo(Reason.SPLIT_AMOUNT_INVALID);
    }

    @Test
    void anEmptyAmountOnARowThatIsNotLastIsRefused() {
        assertThat(refusedWith(-10000, row("1", ""), row("2", "40.00"))).isEqualTo(Reason.SPLIT_AMOUNT_MISSING);
    }

    @Test
    void aSumThatIsOneCentOffIsRefusedWithTheDifference() {
        assertThatThrownBy(() -> SplitParts.build(-10000, List.of(row("1", "60.00"), row("2", "39.99"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SPLIT_SUM_SHORT);
                    assertThat(e.count()).isEqualTo(1);
                });
        assertThatThrownBy(() -> SplitParts.build(-10000, List.of(row("1", "60.00"), row("2", "40.01"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SPLIT_SUM_OVER);
                    assertThat(e.count()).isEqualTo(1);
                });
    }

    @Test
    void aTransactionOfZeroCannotBeSplit() {
        assertThat(refusedWith(0, row("1", "1.00"), row("2", "1.00"))).isEqualTo(Reason.SPLIT_TRANSACTION_ZERO);
    }

    @Test
    void anAmountThatIsNotANumberIsRefused() {
        assertThat(refusedWith(-10000, row("1", "abc"), row("2", "40.00"))).isEqualTo(Reason.SPLIT_AMOUNT_INVALID);
        assertThat(refusedWith(-10000, row("1", "60.001"), row("2", "40.00"))).isEqualTo(Reason.SPLIT_AMOUNT_INVALID);
    }

    @Test
    void aRowWithAnAmountButNoCategoryIsRefusedOnTheCategory() {
        assertThatThrownBy(() -> SplitParts.build(-10000, List.of(row("1", "60.00"), row("", "40.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY);
                    assertThat(e.field()).isEqualTo("category");
                });
        assertThat(refusedWith(-10000, row("x", "60.00"), row("2", "40.00"))).isEqualTo(Reason.UNKNOWN_CATEGORY);
    }

    @Test
    void aNoteOfMoreThanTwoHundredCharactersIsRefused() {
        assertThat(refusedWith(-1000, new Row("1", "4.00", "x".repeat(201)), row("2", "6.00"))).isEqualTo(Reason.SPLIT_NOTE_TOO_LONG);
        assertThat(SplitParts.build(-1000, List.of(new Row("1", "4.00", "x".repeat(200)), row("2", "6.00")))).hasSize(2);
    }

    @Test
    void theMessageOfARefusalNamesNoAmount() {
        assertThatThrownBy(() -> SplitParts.build(-12345, List.of(row("1", "60.00"), row("2", "39.99"))))
                .hasMessageNotContaining("60").hasMessageNotContaining("39").hasMessageNotContaining("123");
    }
}
