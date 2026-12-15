package finances.web;

import java.time.YearMonth;
import java.util.List;

/**
 * A month in a list of choices (issue #826): {@code value} is {@code yyyy-MM}, what the form posts, and {@code text} is what the page shows
 * ({@code December 2026}, through {@link DateText}).
 */
record MonthChoice(String value, String text) {

    static MonthChoice of(String month) {
        return new MonthChoice(month, DateText.monthAndYear(YearMonth.parse(month)));
    }

    static List<MonthChoice> of(List<String> months) {
        return months.stream().map(MonthChoice::of).toList();
    }
}
