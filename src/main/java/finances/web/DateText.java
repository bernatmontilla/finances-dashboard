package finances.web;

import finances.money.Language;
import finances.money.Regional;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The one place that turns a date into the words a page shows (issue #722, docs/product/DESIGN.md): {@code 22 Dec}, {@code 22 Dec 2027} when it is
 * not this year, {@code 5 January 2027} in a sentence or a field; in the language of the installation ({@code docs/decisions/languages.md}). Pure: it has no clock, the caller passes today. Only what is shown changes;
 * booking dates stay plain dates and times stay UTC in storage.
 */
final class DateText {

    /** The forms of one language. Spanish says "de" between the parts of a long date. */
    private record Forms(DateTimeFormatter day, DateTimeFormatter dayWithYear, DateTimeFormatter longDay, DateTimeFormatter dayAndMonth,
                         DateTimeFormatter time, DateTimeFormatter moment, DateTimeFormatter tileMonth, DateTimeFormatter monthName,
                         DateTimeFormatter monthAndYear, DateTimeFormatter shortMonthAndYear) {

        static Forms of(Language language) {
            String of = language == Language.SPANISH ? " 'de' " : " ";
            return new Forms(form("d MMM", language), form("d MMM uuuu", language), form("d" + of + "MMMM" + of + "uuuu", language),
                    form("d" + of + "MMMM", language), form("HH:mm", language), form("d" + of + "MMMM" + of + "uuuu, HH:mm", language),
                    form("MMM", language), form("MMMM", language), form("MMMM" + of + "uuuu", language), form("MMM uuuu", language));
        }

        private static DateTimeFormatter form(String pattern, Language language) {
            return DateTimeFormatter.ofPattern(pattern, language.locale());
        }
    }

    private static final Map<Language, Forms> FORMS = Arrays.stream(Language.values())
            .collect(Collectors.toUnmodifiableMap(language -> language, Forms::of));

    private DateText() {
    }

    private static Forms forms() {
        return FORMS.get(Regional.language());
    }

    /** {@code 22 Dec}, or {@code 22 Dec 2027} when {@code date} is not in the year of {@code today}. */
    static String shortDate(LocalDate date, LocalDate today) {
        return date.getYear() == today.getYear() ? date.format(forms().day()) : date.format(forms().dayWithYear());
    }

    /** {@code 5 January 2027}. */
    static String longDate(LocalDate date) {
        return date.format(forms().longDay());
    }

    /** {@code 5 January}: a day in a sentence that already says which year it is about. */
    static String dayAndMonth(LocalDate date) {
        return date.format(forms().dayAndMonth());
    }

    /** {@code 5 January 2027, 07:10}: the wall time of {@code instant} in {@code zone}. */
    static String moment(Instant instant, ZoneId zone) {
        return instant.atZone(zone).format(forms().moment());
    }

    /** {@code 07:10}: the time of day of {@code instant} in {@code zone}. */
    static String time(Instant instant, ZoneId zone) {
        return instant.atZone(zone).format(forms().time());
    }

    /** The day of the month on a date tile: {@code 5}, never padded (issue #727). */
    static String tileDay(LocalDate date) {
        return Integer.toString(date.getDayOfMonth());
    }

    /** The short month on a date tile: {@code Dec} (issue #727). */
    static String tileMonth(LocalDate date) {
        return date.format(forms().tileMonth());
    }

    /** The name of a month in a sentence or on a button: {@code December} (issue #727). */
    static String monthName(YearMonth month) {
        return month.format(forms().monthName());
    }

    /** A month with its year, as a choice in a list: {@code December 2026} (issue #726). */
    static String monthAndYear(YearMonth month) {
        return month.format(forms().monthAndYear());
    }

    /** A month with its year where a cell has no room for the long form: {@code Dec 2026} (issue #826). */
    static String shortMonthAndYear(YearMonth month) {
        return month.format(forms().shortMonthAndYear());
    }
}
