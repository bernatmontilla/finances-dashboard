package finances.money;

import java.time.Instant;
import java.time.LocalDate;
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
 * The calculations of the monthly review (issue #120, {@code docs/decisions/120-monthly-review.md}): the average of the twelve months
 * before, the difference, the biggest changes, the savings rate and whether the month's data is complete. Pure rules on plain values: no
 * clock, no database, no web layer, nothing logs, all on whole cents with {@code Math.*Exact}. The review service gathers the facts and
 * this class decides; a view only shows what it says (which categories are "biggest changes", whether the month is incomplete).
 */
public final class MonthlyReview {

    private MonthlyReview() {
    }

    /** How many months before the reviewed one make the average. */
    public static final int AVERAGE_MONTHS = 12;

    /** The most categories "biggest changes" lists. */
    public static final int MAX_CHANGES = 5;

    /**
     * One category's spending: {@code id} is null for "no category". {@code spentByMonth} holds what was spent per month, from twelve
     * months before the reviewed one up to and including it; a month that is not in the map had no spending (0).
     */
    public record CategoryFacts(Long id, String name, boolean archived, Map<YearMonth, Long> spentByMonth) {
    }

    /**
     * What an account that has transactions says about how far the month's data reaches. {@code stale} is why its figures are stale now,
     * {@code delivered} its latest delivery, {@code firstBooked} the date of its earliest booked row; each is empty when there is none.
     */
    public record AccountFacts(long id, String name, Optional<Freshness.Stale> stale, Optional<Instant> delivered, Optional<LocalDate> firstBooked) {
    }

    /** Everything the review needs; the service gathers it. {@code historyStart} is the month of the earliest booked row of any account. */
    public record Facts(YearMonth month, Optional<YearMonth> historyStart, List<CategoryFacts> categories, CategoryFacts noCategory,
            long incomeCents, List<AccountFacts> accounts, ZoneId zone) {
    }

    /**
     * One line of the spending table. {@code average} and {@code difference} are empty when there is nothing to compare with (no months
     * of history); {@code difference} is spent minus average.
     */
    public record Line(Long categoryId, String name, boolean archived, long spentCents, OptionalLong averageCents, OptionalLong differenceCents) {
    }

    /** A category that changed against its average; the sign of {@code differenceCents} says above (positive) or below. */
    public record Change(long categoryId, String name, long differenceCents) {

        public boolean above() {
            return differenceCents > 0;
        }
    }

    /** Why a month's data may be incomplete for an account. */
    public enum Why {
        /** The account's figures are stale ({@code stale} says why). */
        STALE,
        /** Its latest delivery is before the end of the month: what came after was not fetched yet. */
        DELIVERED_BEFORE_END,
        /** Its earliest booked row is after the first day of the month: the start of the month may be missing. */
        STARTS_LATE
    }

    /** One reason one account makes the month incomplete; the fields that do not belong to the reason are empty. */
    public record Gap(long accountId, String accountName, Why why, Optional<Freshness.Stale> stale, Optional<Instant> delivered,
            Optional<LocalDate> firstBooked) {
    }

    /**
     * The review of one month. {@code averageMonths} is the n of the average (0 to 12); {@code lines} are the categories with spending or
     * an average, then {@code noCategory}; {@code totalSpentCents} is the sum of all lines. {@code savingsPercent} is empty without income.
     */
    public record Result(YearMonth month, int averageMonths, List<Line> lines, Line noCategory, long totalSpentCents, List<Change> changes,
            long incomeCents, long savingsCents, OptionalLong savingsPercent, List<Gap> gaps) {

        public boolean hasAverage() {
            return averageMonths > 0;
        }

        /** True when some account may not hold the whole month. */
        public boolean incomplete() {
            return !gaps.isEmpty();
        }

        public boolean hasIncome() {
            return incomeCents > 0;
        }
    }

    public static Result review(Facts facts) {
        YearMonth month = facts.month();
        int n = averageMonths(month, facts.historyStart());
        List<Line> lines = new ArrayList<>();
        List<Change> candidates = new ArrayList<>();
        for (CategoryFacts category : facts.categories()) {
            Line line = line(category, month, n);
            if (line.spentCents() != 0 || line.averageCents().orElse(0) != 0) {
                lines.add(line);
            }
        }
        lines.sort(Comparator.comparingLong(Line::spentCents).reversed().thenComparing(line -> line.name().toLowerCase(Locale.ROOT))
                .thenComparing(Line::name).thenComparingLong(Line::categoryId));
        for (Line line : lines) {
            if (n >= 1 && line.differenceCents().orElse(0) != 0) {
                candidates.add(new Change(line.categoryId(), line.name(), line.differenceCents().getAsLong()));
            }
        }
        candidates.sort(Comparator.comparingLong((Change change) -> Math.abs(change.differenceCents())).reversed()
                .thenComparing(change -> change.name().toLowerCase(Locale.ROOT)).thenComparing(Change::name)
                .thenComparingLong(Change::categoryId));
        List<Change> changes = List.copyOf(candidates.subList(0, Math.min(MAX_CHANGES, candidates.size())));
        Line noCategory = line(facts.noCategory(), month, n);
        long total = noCategory.spentCents();
        for (Line line : lines) {
            total = Math.addExact(total, line.spentCents());
        }
        long savings = Math.subtractExact(facts.incomeCents(), total);
        OptionalLong percent = facts.incomeCents() > 0 ? OptionalLong.of(Math.multiplyExact(savings, 100L) / facts.incomeCents())
                : OptionalLong.empty();
        return new Result(month, n, List.copyOf(lines), noCategory, total, changes, facts.incomeCents(), savings, percent,
                gaps(month, month, facts.accounts(), facts.zone()));
    }

    /**
     * How many of the twelve months before {@code month} are not before the month of the earliest booked row: 0 to 12, and 0 when there is
     * no history or it starts in the month itself or later.
     */
    public static int averageMonths(YearMonth month, Optional<YearMonth> historyStart) {
        if (historyStart.isEmpty()) {
            return 0;
        }
        int n = 0;
        for (int back = 1; back <= AVERAGE_MONTHS; back++) {
            if (!month.minusMonths(back).isBefore(historyStart.get())) {
                n++;
            }
        }
        return n;
    }

    /** The sum divided by {@code months}, rounded to the nearest cent, half away from zero. {@code months} must be above 0. */
    public static long average(long sumCents, int months) {
        long divisor = months;
        long quotient = sumCents / divisor;
        long remainder = sumCents % divisor;
        if (Math.multiplyExact(Math.abs(remainder), 2L) >= divisor) {
            quotient = sumCents < 0 ? Math.subtractExact(quotient, 1L) : Math.addExact(quotient, 1L);
        }
        return quotient;
    }

    private static Line line(CategoryFacts category, YearMonth month, int n) {
        long spent = category.spentByMonth().getOrDefault(month, 0L);
        if (n == 0) {
            return new Line(category.id(), category.name(), category.archived(), spent, OptionalLong.empty(), OptionalLong.empty());
        }
        long sum = 0;
        for (int back = 1; back <= n; back++) {
            // The n months counted are the latest ones: history starts at the earliest, so the ones before it are not asked for.
            sum = Math.addExact(sum, category.spentByMonth().getOrDefault(month.minusMonths(back), 0L));
        }
        long average = average(sum, n);
        return new Line(category.id(), category.name(), category.archived(), spent, OptionalLong.of(average),
                OptionalLong.of(Math.subtractExact(spent, average)));
    }

    /**
     * Why the data of the months {@code from} to {@code to} (both included) may be incomplete, account by account: a stale account, a latest
     * delivery before the end of {@code to}, and an earliest booked row after the first day of {@code from}. The monthly review asks it for
     * one month ({@code from == to}), the yearly review (#121) for the months it counts, so both give the same reasons in the same words.
     */
    public static List<Gap> gaps(YearMonth from, YearMonth to, List<AccountFacts> accounts, ZoneId zone) {
        Instant end = to.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant();
        List<Gap> gaps = new ArrayList<>();
        for (AccountFacts account : accounts) {
            if (account.stale().isPresent()) {
                gaps.add(new Gap(account.id(), account.name(), Why.STALE, account.stale(), Optional.empty(), Optional.empty()));
            }
            if (account.delivered().isEmpty() || account.delivered().get().isBefore(end)) {
                gaps.add(new Gap(account.id(), account.name(), Why.DELIVERED_BEFORE_END, Optional.empty(), account.delivered(),
                        Optional.empty()));
            }
            if (account.firstBooked().isPresent() && account.firstBooked().get().isAfter(from.atDay(1))) {
                gaps.add(new Gap(account.id(), account.name(), Why.STARTS_LATE, Optional.empty(), Optional.empty(), account.firstBooked()));
            }
        }
        return List.copyOf(gaps);
    }
}
