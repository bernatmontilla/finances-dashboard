package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** When a text is too long for its row (issue #109): a pure rule, no web layer. */
class LongTextTest {

    @Test
    void aDescriptionIsLongFromSeventyOneCodePointsAndACellFromTwentyFive() {
        assertThat(LongText.isLong("a".repeat(70), LongText.DESCRIPTION)).isFalse();
        assertThat(LongText.isLong("a".repeat(71), LongText.DESCRIPTION)).isTrue();
        assertThat(LongText.isLong("a".repeat(24), LongText.CELL)).isFalse();
        assertThat(LongText.isLong("a".repeat(25), LongText.CELL)).isTrue();
    }

    @Test
    void codePointsCountNotChars() {
        assertThat(LongText.isLong("😀".repeat(71), LongText.DESCRIPTION)).isTrue();
        assertThat(LongText.isLong("😀".repeat(70), LongText.DESCRIPTION)).isFalse();
        assertThat(LongText.isLong("é".repeat(70), LongText.DESCRIPTION)).isFalse();
    }

    @Test
    void runsOfSpacesAndTheEndsDoNotCount() {
        assertThat(LongText.isLong("a".repeat(60) + " ".repeat(20) + "b", LongText.DESCRIPTION)).isFalse();
        assertThat(LongText.isLong("   " + "a".repeat(70) + "   ", LongText.DESCRIPTION)).isFalse();
    }

    @Test
    void nothingIsNotLong() {
        assertThat(LongText.isLong(null, LongText.DESCRIPTION)).isFalse();
        assertThat(LongText.isLong("", LongText.DESCRIPTION)).isFalse();
    }
}
