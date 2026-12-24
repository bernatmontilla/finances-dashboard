package finances.money;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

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

    /**
     * The spending of one month, category by category: {@code lines} are the categories with spending or an average, largest first, then
     * {@code noCategory}. {@code totalAverageCents} is the average of the months' totals, not the sum of the rounded lines; it and the
     * difference are empty when there are no months to compare with.
     */
    public record Spending(int averageMonths, List<Line> lines, Line noCategory, long totalCents, OptionalLong totalAverageCents,
            OptionalLong totalDifferenceCents) {

        public boolean hasAverage() {
            return averageMonths > 0;
        }
    }

    /** The largest categories of a month and what the other ones add up to: {@code lines} and the rest, with "no category" apart from both. */
    public record Largest(List<Line> lines, int otherCount, long otherCents) {
    }

    /** What one counterparty was paid: {@code name} is empty for the payments without one. */
    public record PayeeFacts(String name, Map<YearMonth, Long> spentByMonth) {
    }

    /** One counterparty in one month, compared like a {@link Line}. */
    public record PayeeLine(String name, long spentCents, OptionalLong averageCents, OptionalLong differenceCents) {

        /** Whether there is anything in the month or in the usual one. */
        public boolean any() {
            return spentCents != 0 || averageCents.orElse(0) != 0;
        }
    }

    /** What was spent in one month of a row of months; empty for a month before the first booked payment. */
    public record MonthSpent(YearMonth month, OptionalLong spentCents) {
    }

    /**
     * A month and the {@value #AVERAGE_MONTHS} before it, the oldest first. {@code usualCents} is the average of the whole months before it, also
     * when it is still running; empty without earlier months.
     */
    public record Months(List<MonthSpent> months, OptionalLong usualCents) {
    }

    /** The payments to one counterparty in a month: how many there were and what they add up to. */
    public record Paid(int times, long cents) {
    }

    /**
     * How often something was bought at a counterparty and for how much each time, against the usual. {@code eachCents} is empty when nothing was
     * bought; {@code usualTimesTenths} is the average number of times a month in tenths (35 is 3.5 times), and it and {@code usualEachCents} are
     * empty when nothing was bought in the months before.
     */
    public record Often(int times, OptionalLong eachCents, OptionalLong usualTimesTenths, OptionalLong usualEachCents) {
    }

    /** The days a latest delivery may lie back before the running month is called incomplete: a bank books a payment up to two days late. */
    public static final int DELIVERY_DAYS = 2;

    /** The most counterparties named behind one change. */
    public static final int MAX_BEHIND = 3;

    /** The day that takes in every day of any month. */
    public static final int WHOLE_MONTH = 31;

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
            long incomeCents, long savingsCents, OptionalLong savingsPercent, List<Gap> gaps, OptionalLong totalAverageCents,
            OptionalLong totalDifferenceCents) {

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

    /** The review of a month that is over. */
    public static Result review(Facts facts) {
        return review(facts, Optional.empty());
    }

    /** The review of a month; {@code runningOn} is today for the month that is still running, and empty for a month that is over. */
    public static Result review(Facts facts, Optional<LocalDate> runningOn) {
        YearMonth month = facts.month();
        Spending spending = spending(month, facts.historyStart(), facts.categories(), facts.noCategory());
        List<Change> candidates = new ArrayList<>();
        for (Line line : spending.lines()) {
            if (spending.hasAverage() && line.differenceCents().orElse(0) != 0) {
                candidates.add(new Change(line.categoryId(), line.name(), line.differenceCents().getAsLong()));
            }
        }
        candidates.sort(Comparator.comparingLong((Change change) -> Math.abs(change.differenceCents())).reversed()
                .thenComparing(change -> change.name().toLowerCase(Locale.ROOT)).thenComparing(Change::name)
                .thenComparingLong(Change::categoryId));
        List<Change> changes = List.copyOf(candidates.subList(0, Math.min(MAX_CHANGES, candidates.size())));
        long total = spending.totalCents();
        long savings = Math.subtractExact(facts.incomeCents(), total);
        OptionalLong percent = facts.incomeCents() > 0 ? OptionalLong.of(Math.multiplyExact(savings, 100L) / facts.incomeCents())
                : OptionalLong.empty();
        List<Gap> gaps = gaps(month, facts.accounts(), facts.zone(), runningOn);
        return new Result(month, spending.averageMonths(), spending.lines(), spending.noCategory(), total, changes, facts.incomeCents(), savings,
                percent, gaps, spending.totalAverageCents(), spending.totalDifferenceCents());
    }

    /** The spending of {@code month} per category against the months before it, largest first. */
    public static Spending spending(YearMonth month, Optional<YearMonth> historyStart, List<CategoryFacts> categories, CategoryFacts none) {
        int n = averageMonths(month, historyStart);
        List<Line> lines = new ArrayList<>();
        Map<YearMonth, Long> totals = new HashMap<>();
        none.spentByMonth().forEach((of, cents) -> totals.merge(of, cents, Math::addExact));
        for (CategoryFacts category : categories) {
            category.spentByMonth().forEach((of, cents) -> totals.merge(of, cents, Math::addExact));
            Line line = line(category, month, n);
            if (line.spentCents() != 0 || line.averageCents().orElse(0) != 0) {
                lines.add(line);
            }
        }
        lines.sort(Comparator.comparingLong(Line::spentCents).reversed().thenComparing(line -> line.name().toLowerCase(Locale.ROOT))
                .thenComparing(Line::name).thenComparingLong(Line::categoryId));
        Line total = line(new CategoryFacts(null, "", false, totals), month, n);
        return new Spending(n, List.copyOf(lines), line(none, month, n), total.spentCents(), total.averageCents(), total.differenceCents());
    }

    /** The {@code most} largest categories with money spent in them (one more when it is the only other one), and how many others there are with what they add up to. */
    public static Largest largest(Spending spending, int most) {
        return largest(spending, most, Set.of());
    }

    /** The same, and the categories of {@code always} are listed too, whatever their size. */
    public static Largest largest(Spending spending, int most, Set<Long> always) {
        List<Line> spent = spending.lines().stream().filter(line -> line.spentCents() != 0).toList();
        // A single other category is named: "1 other category" would take the same line and say less.
        int count = spent.size() == most + 1 ? most + 1 : most;
        List<Line> first = spent.stream().filter(line -> line.spentCents() > 0).limit(count).toList();
        List<Line> shown = spent.stream().filter(line -> first.contains(line) || line.spentCents() > 0 && always.contains(line.categoryId())).toList();
        List<Line> others = spending.lines().stream().filter(line -> line.spentCents() != 0 && !shown.contains(line)).toList();
        return new Largest(shown, others.size(), others.stream().mapToLong(Line::spentCents).reduce(0L, Math::addExact));
    }

    /**
     * The last day of the month that counts in the months {@code month} is compared with: the day of today for the running month, so that a
     * month that is not over is compared with the same part of the others, and {@link #WHOLE_MONTH} for a finished one. The last day of a
     * month is a whole month, whatever its number.
     */
    public static int comparedThrough(YearMonth month, LocalDate today) {
        boolean running = YearMonth.from(today).equals(month) && today.getDayOfMonth() < month.lengthOfMonth();
        return running ? today.getDayOfMonth() : WHOLE_MONTH;
    }

    /** The counterparties of a month against their own average of the {@code n} months before, the largest amount first. */
    public static List<PayeeLine> payees(List<PayeeFacts> payees, YearMonth month, int n) {
        List<PayeeLine> lines = new ArrayList<>();
        for (PayeeFacts payee : payees) {
            Line line = line(new CategoryFacts(null, payee.name(), false, payee.spentByMonth()), month, n);
            lines.add(new PayeeLine(payee.name(), line.spentCents(), line.averageCents(), line.differenceCents()));
        }
        lines.sort(Comparator.comparingLong(PayeeLine::spentCents).reversed().thenComparing(line -> line.name().toLowerCase(Locale.ROOT))
                .thenComparing(PayeeLine::name));
        return List.copyOf(lines);
    }

    /**
     * The counterparties behind a change, the one that did most first: those that moved the same way as the change, each by at least a tenth
     * of it, {@value #MAX_BEHIND} at most. Empty when many small ones did it together.
     */
    public static List<PayeeLine> behind(long changeCents, List<PayeeLine> payees) {
        return payees.stream().filter(payee -> Long.signum(payee.differenceCents().orElse(0)) == Long.signum(changeCents) && changeCents != 0)
                .filter(payee -> Math.multiplyExact(Math.abs(payee.differenceCents().getAsLong()), 10L) >= Math.abs(changeCents))
                .sorted(Comparator.comparingLong((PayeeLine payee) -> Math.abs(payee.differenceCents().getAsLong())).reversed()
                        .thenComparing(PayeeLine::name))
                .limit(MAX_BEHIND).toList();
    }

    /** The months up to {@code month} with what was spent in each; {@code spentByMonth} holds whole months, and a month that is not in it had no spending. */
    public static Months months(YearMonth month, Optional<YearMonth> historyStart, Map<YearMonth, Long> spentByMonth) {
        List<MonthSpent> months = new ArrayList<>();
        for (int back = AVERAGE_MONTHS; back >= 0; back--) {
            YearMonth of = month.minusMonths(back);
            boolean known = historyStart.isPresent() && !of.isBefore(historyStart.get());
            months.add(new MonthSpent(of, known ? OptionalLong.of(spentByMonth.getOrDefault(of, 0L)) : OptionalLong.empty()));
        }
        Line line = line(new CategoryFacts(null, "", false, spentByMonth), month, averageMonths(month, historyStart));
        return new Months(List.copyOf(months), line.averageCents());
    }

    /** How often and for how much each time in {@code month}, against the {@code n} months before it. */
    public static Often often(Map<YearMonth, Paid> paid, YearMonth month, int n) {
        Paid now = paid.getOrDefault(month, new Paid(0, 0));
        int times = 0;
        long cents = 0;
        for (int back = 1; back <= n; back++) {
            Paid before = paid.getOrDefault(month.minusMonths(back), new Paid(0, 0));
            times = Math.addExact(times, before.times());
            cents = Math.addExact(cents, before.cents());
        }
        return new Often(now.times(), now.times() == 0 ? OptionalLong.empty() : OptionalLong.of(average(now.cents(), now.times())),
                times == 0 ? OptionalLong.empty() : OptionalLong.of(average(Math.multiplyExact(times, 10L), n)),
                times == 0 ? OptionalLong.empty() : OptionalLong.of(average(cents, times)));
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
     * Why the data of one month may be incomplete. The data of the running month cannot reach its end yet, so there a latest delivery counts
     * only when it is more than {@link #DELIVERY_DAYS} days old: the month is compared with others up to today, and the days after that
     * delivery are missing from it.
     */
    public static List<Gap> gaps(YearMonth month, List<AccountFacts> accounts, ZoneId zone, Optional<LocalDate> runningOn) {
        return gaps(month, month, accounts, zone).stream().filter(gap -> gap.why() != Why.DELIVERED_BEFORE_END || runningOn.isEmpty()
                || gap.delivered().map(at -> at.atZone(zone).toLocalDate().isBefore(runningOn.get().minusDays(DELIVERY_DAYS))).orElse(true)).toList();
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
