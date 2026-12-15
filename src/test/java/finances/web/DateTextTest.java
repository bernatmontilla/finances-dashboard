package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** The one formatter for dates, without the web layer (issue #722). */
class DateTextTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);
    private static final ZoneId AMSTERDAM = ZoneId.of("Europe/Amsterdam");

    @Test
    void aDateOfThisYearHasNoYear() {
        assertThat(DateText.shortDate(LocalDate.of(2026, 12, 22), TODAY)).isEqualTo("22 Dec");
        assertThat(DateText.shortDate(LocalDate.of(2026, 1, 5), TODAY)).isEqualTo("5 Jan");
        assertThat(DateText.shortDate(LocalDate.of(2026, 9, 3), TODAY)).isEqualTo("3 Sep");
    }

    @Test
    void aDateOfAnotherYearHasTheYear() {
        assertThat(DateText.shortDate(LocalDate.of(2027, 12, 22), TODAY)).isEqualTo("22 Dec 2027");
        assertThat(DateText.shortDate(LocalDate.of(2025, 12, 31), TODAY)).isEqualTo("31 Dec 2025");
    }

    @Test
    void aDateTileHasTheDayAndTheShortMonthApart() {
        assertThat(DateText.tileDay(LocalDate.of(2026, 12, 22))).isEqualTo("22");
        assertThat(DateText.tileMonth(LocalDate.of(2026, 12, 22))).isEqualTo("Dec");
        assertThat(DateText.tileDay(LocalDate.of(2027, 1, 5))).isEqualTo("5");
        assertThat(DateText.tileMonth(LocalDate.of(2027, 1, 5))).isEqualTo("Jan");
    }

    @Test
    void theLongFormIsForASentenceOrAField() {
        assertThat(DateText.longDate(LocalDate.of(2027, 1, 5))).isEqualTo("5 January 2027");
        assertThat(DateText.longDate(LocalDate.of(2028, 2, 29))).isEqualTo("29 February 2028");
    }

    @Test
    void aMomentIsTheLocalWallTimeOfAUtcInstant() {
        assertThat(DateText.moment(Instant.parse("2027-01-05T06:10:00Z"), AMSTERDAM)).isEqualTo("5 January 2027, 07:10");
        // Winter time is UTC+1, summer time UTC+2: the same UTC time of day reads one hour later after the change.
        assertThat(DateText.moment(Instant.parse("2027-03-27T12:00:00Z"), AMSTERDAM)).isEqualTo("27 March 2027, 13:00");
        assertThat(DateText.moment(Instant.parse("2027-03-28T12:00:00Z"), AMSTERDAM)).isEqualTo("28 March 2027, 14:00");
    }

    @Test
    void aTimeOfDayIsTheLocalWallTimeAcrossTheSummerTimeChange() {
        assertThat(DateText.time(Instant.parse("2027-01-05T06:10:00Z"), AMSTERDAM)).isEqualTo("07:10");
        assertThat(DateText.time(Instant.parse("2027-03-27T12:00:00Z"), AMSTERDAM)).isEqualTo("13:00");
        assertThat(DateText.time(Instant.parse("2027-03-28T12:00:00Z"), AMSTERDAM)).isEqualTo("14:00");
    }

    @Test
    void aDateTileHasTheDayWithoutPaddingAndTheShortMonth() {
        assertThat(DateText.tileDay(LocalDate.of(2026, 12, 5))).isEqualTo("5");
        assertThat(DateText.tileDay(LocalDate.of(2026, 12, 22))).isEqualTo("22");
        assertThat(DateText.tileMonth(LocalDate.of(2026, 12, 5))).isEqualTo("Dec");
        assertThat(DateText.tileMonth(LocalDate.of(2027, 1, 31))).isEqualTo("Jan");
    }

    @Test
    void aMonthIsNamedInFull() {
        assertThat(DateText.monthName(java.time.YearMonth.of(2026, 12))).isEqualTo("December");
        assertThat(DateText.monthName(java.time.YearMonth.of(2027, 1))).isEqualTo("January");
    }

    @Test
    void aMonthWithItsYearIsNamedInFull() {
        assertThat(DateText.monthAndYear(java.time.YearMonth.of(2026, 12))).isEqualTo("December 2026");
        assertThat(DateText.monthAndYear(java.time.YearMonth.of(2025, 1))).isEqualTo("January 2025");
    }
}
