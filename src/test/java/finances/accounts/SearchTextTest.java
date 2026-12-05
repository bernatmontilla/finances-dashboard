package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The folding of the transactions search (issue #135), without a database or the web layer. */
class SearchTextTest {

    @Test
    void foldsCaseAndAccentsOfLettersOutsideAscii() {
        assertThat(SearchText.fold("Café CAFÉ cafe")).isEqualTo("cafe cafe cafe");
        assertThat(SearchText.fold("Müller")).isEqualTo("muller");
        assertThat(SearchText.fold("Zürbek Ångström Ñandú")).isEqualTo("zurbek angstrom nandu");
        assertThat(SearchText.fold("ÉCOLE")).as("a capital with an accent").isEqualTo("ecole");
    }

    @Test
    void foldsAComposedAndADecomposedLetterToTheSameText() {
        assertThat(SearchText.fold("é")).isEqualTo(SearchText.fold("é")).isEqualTo("e");
    }

    @Test
    void spellsOutLettersThatAreNotABaseLetterWithAMark() {
        assertThat(SearchText.fold("Straße")).isEqualTo("strasse");
        assertThat(SearchText.fold("STRAẞE")).isEqualTo("strasse");
        assertThat(SearchText.fold("Øre Æble Łódźek")).isEqualTo("ore aeble lodzek");
    }

    @Test
    void keepsLettersOfOtherScriptsInTheirLowerCase() {
        assertThat(SearchText.fold("Άλφα")).as("Greek, its tonos is a mark").isEqualTo("αλφα");
        assertThat(SearchText.fold("Привет")).isEqualTo("привет");
    }

    @Test
    void anAsciiTextOnlyLosesItsCaseAndNullStaysNull() {
        assertThat(SearchText.fold("Example Energy 12.34 % _ \\")).isEqualTo("example energy 12.34 % _ \\");
        assertThat(SearchText.fold("")).isEmpty();
        assertThat(SearchText.fold(null)).isNull();
    }

    @Test
    void aRowIsItsFoldedTextsOnePerLineAndNeverNull() {
        assertThat(SearchText.forRow("Café Voorbeeld", "Betaling", null, "betaling")).isEqualTo("cafe voorbeeld\nbetaling");
        assertThat(SearchText.forRow(null, "", null, null)).isEmpty();
    }

    @Test
    void aFinalSigmaIsASigmaAndAPhraseOfMarksOnlyIsNotEmpty() {
        assertThat(SearchText.fold("\u039f\u03a3")).isEqualTo(SearchText.fold("\u03bf\u03c3")).isEqualTo("\u03bf\u03c3");
        assertThat(SearchText.phrase("\u0301")).isEqualTo("\u0301");
    }

    @Test
    void aPhraseHasNoLineBreak() {
        assertThat(SearchText.phrase("Café\nVoorbeeld")).isEqualTo("cafe voorbeeld");
    }
}
