package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;

/** The age badge says how old a figure is in a word or two; the full phrase stays in the part that opens. */
class ShortAgeTest {

    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle("messages");

    private static String shown(long days) {
        ShortAge age = ShortAge.of(days);
        return new java.text.MessageFormat(MESSAGES.getString(age.key())).format(new Object[] {age.arg()});
    }

    @Test
    void today() {
        assertThat(shown(0)).isEqualTo("today");
    }

    @Test
    void yesterday() {
        assertThat(shown(1)).isEqualTo("yesterday");
    }

    @Test
    void aFewDaysAreDays() {
        assertThat(shown(2)).isEqualTo("2 d");
        assertThat(shown(13)).isEqualTo("13 d");
    }

    @Test
    void twoWeeksAndMoreAreWholeWeeksRoundedDown() {
        assertThat(shown(14)).isEqualTo("2 w");
        assertThat(shown(20)).isEqualTo("2 w");
        assertThat(shown(21)).isEqualTo("3 w");
        assertThat(shown(400)).isEqualTo("57 w");
    }

    @Test
    void aNegativeCountIsToday() {
        assertThat(shown(-1)).isEqualTo("today");
    }
}
