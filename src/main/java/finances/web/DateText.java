package finances.web;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The one place that turns a date into the words a page shows (issue #722, docs/product/DESIGN.md): {@code 22 Dec}, {@code 22 Dec 2027} when it is
 * not this year, {@code 5 January 2027} in a sentence or a field. Pure: it has no clock, the caller passes today. Only what is shown changes;
 * booking dates stay plain dates and times stay UTC in storage.
 */
final class DateText {

    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_WITH_YEAR = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter DAY_AND_MONTH = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("d MMMM uuuu, HH:mm", Locale.ENGLISH);

    private static final DateTimeFormatter TILE_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH_NAME = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH_AND_YEAR = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_MONTH_AND_YEAR = DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH);

    private DateText() {
    }

    /** {@code 22 Dec}, or {@code 22 Dec 2027} when {@code date} is not in the year of {@code today}. */
    static String shortDate(LocalDate date, LocalDate today) {
        return date.getYear() == today.getYear() ? date.format(SHORT) : date.format(SHORT_WITH_YEAR);
    }

    /** {@code 5 January 2027}. */
    static String longDate(LocalDate date) {
        return date.format(LONG);
    }

    /** {@code 5 January}: a day in a sentence that already says which year it is about. */
    static String dayAndMonth(LocalDate date) {
        return date.format(DAY_AND_MONTH);
    }

    /** {@code 5 January 2027, 07:10}: the wall time of {@code instant} in {@code zone}. */
    static String moment(Instant instant, ZoneId zone) {
        return instant.atZone(zone).format(MOMENT);
    }

    /** {@code 07:10}: the time of day of {@code instant} in {@code zone}. */
    static String time(Instant instant, ZoneId zone) {
        return instant.atZone(zone).format(TIME);
    }

    /** The day of the month on a date tile: {@code 5}, never padded (issue #727). */
    static String tileDay(LocalDate date) {
        return Integer.toString(date.getDayOfMonth());
    }

    /** The short month on a date tile: {@code Dec} (issue #727). */
    static String tileMonth(LocalDate date) {
        return date.format(TILE_MONTH);
    }

    /** The name of a month in a sentence or on a button: {@code December} (issue #727). */
    static String monthName(YearMonth month) {
        return month.format(MONTH_NAME);
    }

    /** A month with its year, as a choice in a list: {@code December 2026} (issue #726). */
    static String monthAndYear(YearMonth month) {
        return month.format(MONTH_AND_YEAR);
    }

    /** A month with its year where a cell has no room for the long form: {@code Dec 2026} (issue #826). */
    static String shortMonthAndYear(YearMonth month) {
        return month.format(SHORT_MONTH_AND_YEAR);
    }
}
