package finances.testing;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * A list-row date the way a page writes it, for tests (issue #827): {@code 22 Dec}, or {@code 22 Dec 2027} when the date is not in the year of
 * {@code today}. It has no clock: the caller passes the app's today ({@code accounts.today()} or {@code LocalDate.now(clock)}), so the test and the
 * page never read "now" separately. It does not call {@code DateText}, so the expectation stays independent of the code under test.
 */
public final class ShownDates {

    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_WITH_YEAR = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);

    private ShownDates() {
    }

    public static String shortDate(LocalDate date, LocalDate today) {
        return date.getYear() == today.getYear() ? date.format(SHORT) : date.format(SHORT_WITH_YEAR);
    }

    /** A month the way a page writes it (issue #826): {@code December 2026}. */
    public static String month(YearMonth month) {
        return month.format(MONTH);
    }
}
