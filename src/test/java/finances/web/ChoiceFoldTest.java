package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ChoiceFoldTest {

    private static List<Integer> numbers(int count) {
        return IntStream.rangeClosed(1, count).boxed().toList();
    }

    @Test
    void anEmptyListHasNothingInViewAndNoFold() {
        var fold = ChoiceFold.split(List.<Integer>of(), n -> true);
        assertThat(fold.isEmpty()).isTrue();
        assertThat(fold.hasFold()).isFalse();
    }

    @Test
    void sevenRowsAreNeverFolded() {
        var fold = ChoiceFold.split(numbers(7), n -> n == 1);
        assertThat(fold.inView()).containsExactlyElementsOf(numbers(7));
        assertThat(fold.hasFold()).isFalse();
    }

    @Test
    void thePreferredRowsStayInViewAndTheRestIsFoldedInOrder() {
        var fold = ChoiceFold.split(numbers(40), n -> n == 5 || n == 9 || n == 30);
        assertThat(fold.inView()).containsExactly(5, 9, 30);
        assertThat(fold.folded()).hasSize(37).startsWith(1, 2, 3, 4, 6).doesNotContain(5, 9, 30);
    }

    @Test
    void morePreferredRowsThanSevenKeepTheFirstSevenInViewAndFoldTheOthers() {
        var fold = ChoiceFold.split(numbers(20), n -> n <= 10);
        assertThat(fold.inView()).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(fold.folded()).containsExactlyElementsOf(IntStream.rangeClosed(8, 20).boxed().toList());
    }

    @Test
    void withNoPreferredRowTheFirstSevenAreInView() {
        var fold = ChoiceFold.split(numbers(12), n -> false);
        assertThat(fold.inView()).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(fold.folded()).containsExactly(8, 9, 10, 11, 12);
    }

    @Test
    void aWholeListIsNeverFolded() {
        var fold = ChoiceFold.whole(numbers(50));
        assertThat(fold.inView()).hasSize(50);
        assertThat(fold.hasFold()).isFalse();
    }

    @Test
    void aRowThatMustStayIsInViewEvenWhenSevenOthersArePreferredAndTakesOnePlace() {
        var fold = ChoiceFold.split(numbers(30), n -> n <= 10, n -> n == 25);
        assertThat(fold.inView()).containsExactly(1, 2, 3, 4, 5, 6, 25);
        assertThat(fold.folded()).hasSize(23).doesNotContain(25);
    }

    @Test
    void eightRowsIsTheFirstSizeThatFolds() {
        var fold = ChoiceFold.split(numbers(8), n -> false);
        assertThat(fold.inView()).hasSize(7);
        assertThat(fold.folded()).containsExactly(8);
    }
}
