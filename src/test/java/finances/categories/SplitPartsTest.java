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

    // ----- advanced parts (issue #156): a free name in place of a category

    private static Row advanced(String person, String amount) {
        return new Row("", person, amount, "");
    }

    @Test
    void aRowWithAPersonAndAnAmountIsAnAdvancedPartWithNoCategory() {
        List<SplitParts.Part> parts = SplitParts.build(-9000, List.of(row("1", "30.00"), advanced("  Robin Example ", "30.00"), advanced("Alex Sample", "30.00")));

        assertThat(parts).extracting(SplitParts.Part::categoryId).containsExactly(1L, null, null);
        assertThat(parts).extracting(SplitParts.Part::person).containsExactly(null, "Robin Example", "Alex Sample");
        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(-3000L, -3000L, -3000L);
        assertThat(parts).extracting(SplitParts.Part::isAdvance).containsExactly(false, true, true);
    }

    @Test
    void aCategoryAndAPersonInOneRowIsRefused() {
        assertThatThrownBy(() -> SplitParts.build(-9000, List.of(new Row("1", "Robin Example", "30.00", ""), row("2", "60.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SPLIT_PART_BOTH);
                    assertThat(e.field()).isEqualTo("person");
                }).hasMessageNotContaining("Robin");
    }

    @Test
    void aPersonOverAHundredCharactersIsRefusedAndOneOfExactlyAHundredIsKept() {
        assertThat(refusedWith(-1000, advanced("x".repeat(101), "4.00"), row("1", "6.00"))).isEqualTo(Reason.ADVANCE_PERSON_TOO_LONG);

        List<SplitParts.Part> parts = SplitParts.build(-1000, List.of(advanced("x".repeat(100), "4.00"), row("1", "6.00")));

        assertThat(parts.getFirst().person()).hasSize(100);
    }

    @Test
    void aRowWithOnlyAPersonTakesTheRemainderWhenItIsTheLastOne() {
        List<SplitParts.Part> parts = SplitParts.build(-9000, List.of(row("1", "30.00"), advanced("Robin Example", "30.00"), advanced("Alex Sample", "")));

        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(-3000L, -3000L, -3000L);
        assertThat(parts.getLast().person()).isEqualTo("Alex Sample");
    }

    @Test
    void anAdvancedPartCountsInTheSumLikeAnyOther() {
        assertThatThrownBy(() -> SplitParts.build(-9000, List.of(row("1", "30.00"), advanced("Robin Example", "30.00"), advanced("Alex Sample", "29.99"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SPLIT_SUM_SHORT);
                    assertThat(e.count()).isEqualTo(1);
                });
    }

    @Test
    void aRowWithAnAmountButNeitherCategoryNorPersonIsStillRefusedOnTheCategory() {
        assertThat(refusedWith(-9000, row("1", "30.00"), advanced("", "60.00"))).isEqualTo(Reason.UNKNOWN_CATEGORY);
    }

    @Test
    void aPersonAloneWithNoAmountIsAPartThatCountsTowardsTheMinimumOfTwo() {
        assertThat(refusedWith(-1000, advanced("Robin Example", ""))).isEqualTo(Reason.SPLIT_TOO_FEW);
    }

    // ----- a part without a category (issue #258)

    @Test
    void noneIsAPartWithoutACategoryAndCanTakeTheRemainder() {
        List<SplitParts.Part> parts = SplitParts.build(-9000, List.of(row("1", "30.00"), new SplitParts.Row("none", "", "20.00", "cash"),
                new SplitParts.Row("none", "", "", "")));

        assertThat(parts).extracting(SplitParts.Part::isNoCategory).containsExactly(false, true, true);
        assertThat(parts).extracting(SplitParts.Part::categoryId).containsExactly(1L, null, null);
        assertThat(parts).extracting(SplitParts.Part::amountCents).containsExactly(-3000L, -2000L, -4000L);
        assertThat(parts.get(1).note()).isEqualTo("cash");
    }

    @Test
    void aSplitOfOnlyNoCategoryPartsIsAllowedAndNoneWithAPersonIsRefused() {
        assertThat(SplitParts.build(-1000, List.of(new SplitParts.Row("none", "", "4.00", ""), new SplitParts.Row("none", "", "", ""))))
                .extracting(SplitParts.Part::amountCents).containsExactly(-400L, -600L);
        assertThatThrownBy(() -> SplitParts.build(-1000, List.of(new SplitParts.Row("none", "Robin Example", "4.00", ""), row("1", "6.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.SPLIT_PART_BOTH));
        assertThatThrownBy(() -> SplitParts.build(-1000, List.of(new SplitParts.Row("none", "", "4.00", ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.SPLIT_TOO_FEW));
        assertThatThrownBy(() -> SplitParts.build(-1000, List.of(new SplitParts.Row("None", "", "4.00", ""), row("1", "6.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.UNKNOWN_CATEGORY));
    }

    @Test
    void aPartHasExactlyOneOfACategoryAPersonOrNoCategory() {
        assertThatThrownBy(() -> new SplitParts.Part(null, null, false, -100, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SplitParts.Part(1L, null, true, -100, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SplitParts.Part(null, "Robin Example", true, -100, null)).isInstanceOf(IllegalArgumentException.class);
    }

    // ----- the row of a refusal, as numbered on the page (issue #708)

    private static CategoryException refusal(long transactionCents, Row... rows) {
        try {
            SplitParts.build(transactionCents, List.of(rows));
        } catch (CategoryException e) {
            return e;
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void aRefusalNamesTheRowAsPostedNotAmongTheUsedRows() {
        CategoryException invalid = refusal(-10000, row("1", "10.00"), row("", ""), row("2", "abc"));
        assertThat(invalid.reason()).isEqualTo(Reason.SPLIT_AMOUNT_INVALID);
        assertThat(invalid.field()).isEqualTo("amount");
        assertThat(invalid.row()).isEqualTo(3);

        CategoryException note = refusal(-10000, row("1", "10.00"), row("", ""), new Row("2", "", "5.00", "x".repeat(201)));
        assertThat(note.reason()).isEqualTo(Reason.SPLIT_NOTE_TOO_LONG);
        assertThat(note.field()).isEqualTo("note");
        assertThat(note.row()).isEqualTo(3);
    }

    @Test
    void everyRefusalAboutOneFieldOfOneRowCarriesThatRow() {
        CategoryException both = refusal(-10000, row("1", "10.00"), new Row("2", "Robin Example", "10.00", ""));
        assertThat(both.reason()).isEqualTo(Reason.SPLIT_PART_BOTH);
        assertThat(both.field()).isEqualTo("person");
        assertThat(both.row()).isEqualTo(2);

        CategoryException person = refusal(-10000, row("1", "10.00"), new Row("", "x".repeat(101), "10.00", ""));
        assertThat(person.reason()).isEqualTo(Reason.ADVANCE_PERSON_TOO_LONG);
        assertThat(person.row()).isEqualTo(2);

        CategoryException missing = refusal(-10000, row("1", ""), row("2", "10.00"));
        assertThat(missing.reason()).isEqualTo(Reason.SPLIT_AMOUNT_MISSING);
        assertThat(missing.row()).isEqualTo(1);

        CategoryException negative = refusal(-10000, row("1", "10.00"), row("2", "-5.00"));
        assertThat(negative.reason()).isEqualTo(Reason.SPLIT_NEGATIVE_AMOUNT);
        assertThat(negative.row()).isEqualTo(2);

        CategoryException zero = refusal(-10000, row("1", "10.00"), row("2", "0.00"));
        assertThat(zero.reason()).isEqualTo(Reason.SPLIT_PART_ZERO);
        assertThat(zero.row()).isEqualTo(2);

        CategoryException category = refusal(-10000, row("1", "10.00"), row("", ""), row("abc", "10.00"));
        assertThat(category.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY);
        assertThat(category.field()).isEqualTo("category");
        assertThat(category.row()).isEqualTo(3);
    }

    @Test
    void aRefusalAboutTheAmountsTogetherOrTheWholeFormHasNoRow() {
        assertThat(refusal(-10000, row("1", "10.00"), row("2", "20.00")).row()).as("sum short").isZero();
        assertThat(refusal(-10000, row("1", "80.00"), row("2", "40.00")).row()).as("sum over").isZero();
        assertThat(refusal(-10000, row("1", "100.00"), row("2", "")).row()).as("remainder zero").isZero();
        assertThat(refusal(-10000, row("1", "120.00"), row("2", "")).row()).as("remainder negative").isZero();
        assertThat(refusal(-10000, row("1", "100.00")).row()).as("too few").isZero();
        assertThat(refusal(0, row("1", "10.00"), row("2", "10.00")).row()).as("transaction zero").isZero();
    }

    @Test
    void thePartsKeepTheRowTheyCameFromAndTheMessageNeverHoldsIt() {
        List<SplitParts.Part> parts = SplitParts.build(-10000, List.of(row("1", "60.00"), row("", ""), row("2", "")));

        assertThat(parts).extracting(SplitParts.Part::row).containsExactly(1, 3);
        assertThat(refusal(-10000, row("1", "10.00"), row("", ""), row("2", "abc")).getMessage()).isEqualTo("refused: SPLIT_AMOUNT_INVALID (amount)");
    }
}
