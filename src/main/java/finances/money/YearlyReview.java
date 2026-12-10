package finances.money;

import java.time.Month;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The calculations of the yearly review (issue #121, {@code docs/decisions/121-yearly-review.md}): month totals, the year's totals, the
 * savings rate, the months furthest above and below the year's average spending, the spending per category against the same months of the
 * year before, income per source, and whether the data is complete. Pure rules on plain values: no clock, no database, no web layer, nothing
 * logs, all on whole cents with {@code Math.*Exact}. The review service gathers the facts (from the same sources as the monthly review, so
 * a month here is the monthly review's month to the cent) and this class decides; a view only shows what it says.
 *
 * <p>A month is <i>counted</i> when it is over (not after {@code lastMonth}) and not before the month the history starts in. A month before
 * the history is "no data", never a 0 in an average or a total.
 */
public final class YearlyReview {

    private YearlyReview() {
    }

    /**
     * What an income source brought in per month: only the months that had a figure are in the maps. {@code id} is the source's id when the
     * transactions page can list its payments (issue #576), 0 when it cannot (the source the dashboard keeps itself, or none known).
     */
    public record SourceFacts(String name, Map<YearMonth, Long> expectedByMonth, Map<YearMonth, Long> receivedByMonth, long id) {

        public SourceFacts(String name, Map<YearMonth, Long> expectedByMonth, Map<YearMonth, Long> receivedByMonth) {
            this(name, expectedByMonth, receivedByMonth, 0);
        }
    }

    /**
     * Everything the review needs; the service gathers it. {@code lastMonth} is the last month of the year that is over (December, or the
     * month before the current one). {@code categories} and {@code noCategory} hold what was spent per month for this year and the year
     * before, {@code incomeByMonth} all income per counted month (as the income page shows it), {@code otherIncomeByMonth} the part of it that
     * counts for no source.
     */
    public record Facts(int year, YearMonth lastMonth, Optional<YearMonth> historyStart, List<MonthlyReview.CategoryFacts> categories,
            MonthlyReview.CategoryFacts noCategory, Map<YearMonth, Long> incomeByMonth, List<SourceFacts> sources,
            Map<YearMonth, Long> otherIncomeByMonth, List<MonthlyReview.AccountFacts> accounts, ZoneId zone) {
    }

    /** One month of the table: {@code counted} is false for a month before the history, which has no figures. */
    public record MonthRow(YearMonth month, boolean counted, long incomeCents, long spentCents) {
    }

    /** A month that spent most above or below the year's average; {@code differenceCents} is spent minus average, signed. */
    public record Furthest(YearMonth month, long differenceCents) {
    }

    /**
     * One category for the year. {@code previousCents} and {@code differenceCents} (this year minus the year before) are empty without a
     * comparison. {@code monthsCents} has one entry per month of {@link Result#months()}, in the same order: empty for a month that is not
     * counted, otherwise what the category spent in it (0 when nothing). The counted entries add up to {@code spentCents}.
     */
    public record Line(Long categoryId, String name, boolean archived, long spentCents, OptionalLong previousCents,
            OptionalLong differenceCents, List<OptionalLong> monthsCents) {
    }

    /** What one income source brought in over the counted months: {@code expectedCents} is empty when no month had an expected amount. */
    public record SourceLine(String name, OptionalLong expectedCents, long receivedCents, long id) {

        public SourceLine(String name, OptionalLong expectedCents, long receivedCents) {
            this(name, expectedCents, receivedCents, 0);
        }
    }

    /** How far the year before can be compared with. */
    public enum Before {
        /** The history reaches back to the start of the year before: every category is compared with the same months. */
        COMPARED,
        /** The history starts inside the year before: not a full year to compare with. */
        PARTLY,
        /** There is no history in the year before. */
        NONE
    }

    /**
     * The review of one year. {@code months} lists January to {@code lastMonth}; {@code countedMonths} is how many of them are counted.
     * {@code firstCounted} and {@code lastCounted} are empty when none is. {@code startsIn} is the history's month when it starts after
     * January of the year. {@code beforeGaps} are the accounts that start after January of the year before, when the comparison is made (the
     * history start is the earliest account's, so a later one may leave the year before without its first months). {@code averageSpentCents}, {@code above} and {@code below} need counted months (the last two at least two).
     */
    public record Result(int year, List<MonthRow> months, int countedMonths, Optional<YearMonth> firstCounted, Optional<YearMonth> lastCounted,
            boolean yearOver, Optional<YearMonth> startsIn, long incomeCents, long spentCents, long savingsCents, OptionalLong savingsPercent,
            OptionalLong averageSpentCents, Optional<Furthest> above, Optional<Furthest> below, Before before, Optional<YearMonth> beforeFrom,
            List<Line> categories, Line noCategory, List<SourceLine> sources, long otherIncomeCents, List<MonthlyReview.Gap> gaps,
            List<MonthlyReview.Gap> beforeGaps) {

        public boolean hasCounted() {
            return countedMonths > 0;
        }

        public boolean hasIncome() {
            return incomeCents > 0;
        }

        /** True when an account starts after the first day of the year before: the comparison may lack its first months. */
        public boolean beforeIncomplete() {
            return !beforeGaps.isEmpty();
        }

        public boolean compared() {
            return before == Before.COMPARED;
        }

        /** True when some account may not hold the whole counted period. */
        public boolean incomplete() {
            return !gaps.isEmpty();
        }
    }

    public static Result review(Facts facts) {
        int year = facts.year();
        YearMonth january = YearMonth.of(year, Month.JANUARY);
        YearMonth last = facts.lastMonth();
        YearMonth firstCounted = facts.historyStart().map(start -> start.isAfter(january) ? start : january).orElse(null);
        boolean any = firstCounted != null && !firstCounted.isAfter(last);
        List<MonthRow> rows = new ArrayList<>();
        long income = 0;
        long spent = 0;
        int counted = 0;
        for (YearMonth month = january; !month.isAfter(last); month = month.plusMonths(1)) {
            boolean isCounted = any && !month.isBefore(firstCounted);
            if (!isCounted) {
                rows.add(new MonthRow(month, false, 0, 0));
                continue;
            }
            long monthIncome = facts.incomeByMonth().getOrDefault(month, 0L);
            long monthSpent = spentIn(facts, month);
            rows.add(new MonthRow(month, true, monthIncome, monthSpent));
            income = Math.addExact(income, monthIncome);
            spent = Math.addExact(spent, monthSpent);
            counted++;
        }
        long savings = Math.subtractExact(income, spent);
        OptionalLong percent = income > 0 ? OptionalLong.of(Math.multiplyExact(savings, 100L) / income) : OptionalLong.empty();
        OptionalLong average = counted > 0 ? OptionalLong.of(MonthlyReview.average(spent, counted)) : OptionalLong.empty();
        Optional<Furthest> above = Optional.empty();
        Optional<Furthest> below = Optional.empty();
        if (counted >= 2) {
            for (MonthRow row : rows) {
                if (!row.counted()) {
                    continue;
                }
                long difference = Math.subtractExact(row.spentCents(), average.getAsLong());
                if (difference > 0 && (above.isEmpty() || difference > above.get().differenceCents())) {
                    above = Optional.of(new Furthest(row.month(), difference));
                }
                if (difference < 0 && (below.isEmpty() || difference < below.get().differenceCents())) {
                    below = Optional.of(new Furthest(row.month(), difference));
                }
            }
        }
        Before before = before(january, facts.historyStart());
        Optional<YearMonth> beforeFrom = before == Before.PARTLY ? facts.historyStart() : Optional.empty();
        List<Line> lines = new ArrayList<>();
        for (MonthlyReview.CategoryFacts category : facts.categories()) {
            Line line = line(category, facts, any ? firstCounted : null, before);
            if (line.spentCents() != 0 || line.previousCents().orElse(0) != 0) {
                lines.add(line);
            }
        }
        lines.sort(Comparator.comparingLong(Line::spentCents).reversed().thenComparing(line -> line.name().toLowerCase(Locale.ROOT))
                .thenComparing(Line::name).thenComparingLong(Line::categoryId));
        Line noCategory = line(facts.noCategory(), facts, any ? firstCounted : null, before);
        List<SourceLine> sources = new ArrayList<>();
        long other = 0;
        if (any) {
            for (SourceFacts source : facts.sources()) {
                sources.add(sourceLine(source, firstCounted, last));
            }
            other = sum(facts.otherIncomeByMonth(), firstCounted, last);
        }
        List<MonthlyReview.Gap> gaps = any ? MonthlyReview.gaps(firstCounted, last, facts.accounts(), facts.zone()) : List.of();
        List<MonthlyReview.Gap> beforeGaps = List.of();
        if (before == Before.COMPARED) {
            YearMonth start = january.minusYears(1);
            beforeGaps = MonthlyReview.gaps(start, start, facts.accounts(), facts.zone()).stream()
                    .filter(gap -> gap.why() == MonthlyReview.Why.STARTS_LATE).toList();
        }
        Optional<YearMonth> startsIn = facts.historyStart().filter(start -> start.isAfter(january));
        return new Result(year, List.copyOf(rows), counted, any ? Optional.of(firstCounted) : Optional.empty(),
                any ? Optional.of(last) : Optional.empty(), last.getMonth() == Month.DECEMBER, startsIn, income, spent, savings, percent, average,
                above, below, before, beforeFrom, List.copyOf(lines), noCategory, List.copyOf(sources), other, gaps, beforeGaps);
    }

    /** What the year before allows: history from its January on compares, history inside it does not, nothing earlier means no year. */
    private static Before before(YearMonth january, Optional<YearMonth> historyStart) {
        if (historyStart.isEmpty()) {
            return Before.NONE;
        }
        YearMonth start = historyStart.get();
        if (!start.isAfter(january.minusYears(1))) {
            return Before.COMPARED;
        }
        return start.isBefore(january) ? Before.PARTLY : Before.NONE;
    }

    /** A month's spending: the sum over every category and "no category". */
    private static long spentIn(Facts facts, YearMonth month) {
        long total = facts.noCategory().spentByMonth().getOrDefault(month, 0L);
        for (MonthlyReview.CategoryFacts category : facts.categories()) {
            total = Math.addExact(total, category.spentByMonth().getOrDefault(month, 0L));
        }
        return total;
    }

    /**
     * A category for the counted months of the year and, when the history allows, the same months of the year before (January to the last
     * month: a partial year is never compared with a full one).
     */
    private static Line line(MonthlyReview.CategoryFacts category, Facts facts, YearMonth firstCounted, Before before) {
        long spent = 0;
        List<OptionalLong> months = new ArrayList<>();
        for (YearMonth month = YearMonth.of(facts.year(), Month.JANUARY); !month.isAfter(facts.lastMonth()); month = month.plusMonths(1)) {
            if (firstCounted == null || month.isBefore(firstCounted)) {
                months.add(OptionalLong.empty());
                continue;
            }
            long inMonth = category.spentByMonth().getOrDefault(month, 0L);
            spent = Math.addExact(spent, inMonth);
            months.add(OptionalLong.of(inMonth));
        }
        if (before != Before.COMPARED) {
            return new Line(category.id(), category.name(), category.archived(), spent, OptionalLong.empty(), OptionalLong.empty(),
                    List.copyOf(months));
        }
        long previous = 0;
        for (int month = 1; month <= facts.lastMonth().getMonthValue(); month++) {
            previous = Math.addExact(previous, category.spentByMonth().getOrDefault(YearMonth.of(facts.year() - 1, month), 0L));
        }
        return new Line(category.id(), category.name(), category.archived(), spent, OptionalLong.of(previous),
                OptionalLong.of(Math.subtractExact(spent, previous)), List.copyOf(months));
    }

    private static SourceLine sourceLine(SourceFacts source, YearMonth from, YearMonth to) {
        boolean anyExpected = false;
        long expected = 0;
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            Long value = source.expectedByMonth().get(month);
            if (value != null) {
                anyExpected = true;
                expected = Math.addExact(expected, value);
            }
        }
        return new SourceLine(source.name(), anyExpected ? OptionalLong.of(expected) : OptionalLong.empty(),
                sum(source.receivedByMonth(), from, to), source.id());
    }

    private static long sum(Map<YearMonth, Long> byMonth, YearMonth from, YearMonth to) {
        long total = 0;
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            total = Math.addExact(total, byMonth.getOrDefault(month, 0L));
        }
        return total;
    }
}
