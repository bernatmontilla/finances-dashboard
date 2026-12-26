package finances.money;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/**
 * What is worth telling about everyday spending without a budget (docs/decisions/spending-messages.md): how the last seven days compare with a usual
 * week, and which categories run well above their usual in the running month. Pure rules on plain values, like {@link MonthlyReview}: no clock, no
 * database, nothing logs, all on whole cents with {@code Math.*Exact}.
 */
public final class SpendingSignals {

    private SpendingSignals() {
    }

    /** The days of a week. */
    public static final int DAYS = 7;

    /** The most weeks before that make the usual week. */
    public static final int USUAL_WEEKS = 12;

    /** Below this many weeks of history there is no usual week. */
    public static final int LEAST_WEEKS = 4;

    /** What a category must be above its usual week to be named: less than ten (of whatever the currency is) is not worth a word. */
    public static final long NAMED_FROM_CENTS = 1_000;

    /** The earlier months with spending in it a category needs before it can run high. */
    public static final int HIGH_MONTHS = 3;

    /**
     * When a category runs high, the owner's choice in Settings: at least {@code percent} above its usual by this day, at least {@code fromCents} and one
     * {@code partOfMonth}th of a whole usual month above it, and at least {@code payments} payments this month.
     */
    public enum Sensitivity {
        FEWER(100, 6_000, 3, 4), NORMAL(50, 3_000, 5, 3), MORE(25, 1_500, 10, 2);

        private final int percent;
        private final long fromCents;
        private final int partOfMonth;
        private final int payments;

        Sensitivity(int percent, long fromCents, int partOfMonth, int payments) {
            this.percent = percent;
            this.fromCents = fromCents;
            this.partOfMonth = partOfMonth;
            this.payments = payments;
        }

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The least amount above the usual, in cents of the currency of the installation. */
        public long fromCents() {
            return fromCents;
        }

        public static Optional<Sensitivity> of(String code) {
            return Arrays.stream(values()).filter(one -> one.code().equals(code)).findFirst();
        }

        private boolean high(long differenceCents, long usualCents, long usualMonthCents, int paid) {
            return differenceCents >= fromCents && paid >= payments && Math.multiplyExact(differenceCents, 100L) >= Math.multiplyExact(usualCents, (long) percent)
                    && Math.multiplyExact(differenceCents, (long) partOfMonth) >= usualMonthCents;
        }
    }

    /** One payment or a part of it, as spending: {@code cents} is positive for money spent and negative for money back; {@code payee} is empty without a name. */
    public record Spent(LocalDate on, Long categoryId, String payee, long cents) {
    }

    /** Against the usual week: a difference up to a tenth of the usual is as usual. */
    public enum Level {
        MORE, USUAL, LESS
    }

    /** The category furthest above its usual week, by how much, and the counterparty that did most of it (empty when none did half of it or it has no name). */
    public record Above(long categoryId, long differenceCents, Optional<String> payee) {
    }

    /**
     * Seven days, {@code from} and {@code to} included. {@code usualCents} is the average of the {@code weeks} weeks before them, empty below
     * {@value #LEAST_WEEKS} weeks of history; {@code above} is empty then, and when no category is far enough above its usual week. {@code complete} is
     * false when the data of an account may not reach the end of {@code to}: what is missing can only add spending, so then only {@link Level#MORE} is sure.
     */
    public record Week(LocalDate from, LocalDate to, int weeks, long spentCents, OptionalLong usualCents, Optional<Above> above, boolean complete) {

        /** Whether the comparison may be told: the days are complete, or it is more than usual whatever is missing. */
        public boolean sure() {
            return complete || level().filter(level -> level == Level.MORE).isPresent();
        }

        /** Spent minus usual; empty without a usual week. */
        public OptionalLong differenceCents() {
            return usualCents.isEmpty() ? OptionalLong.empty() : OptionalLong.of(Math.subtractExact(spentCents, usualCents.getAsLong()));
        }

        /** Empty without a usual week. */
        public Optional<Level> level() {
            if (usualCents.isEmpty()) {
                return Optional.empty();
            }
            long difference = differenceCents().getAsLong();
            if (Math.multiplyExact(Math.abs(difference), 10L) <= Math.abs(usualCents.getAsLong())) {
                return Optional.of(Level.USUAL);
            }
            return Optional.of(difference > 0 ? Level.MORE : Level.LESS);
        }
    }

    /**
     * The seven days up to and including {@code to} against the weeks before them.
     *
     * @param historyFrom the first day from which every account that is paid from has data: only weeks that start on or after it count
     * @param payments the everyday spending of at least the {@value #USUAL_WEEKS} weeks before and the week itself; other days are left out
     * @param complete whether the data of all those accounts reaches the end of {@code to}
     */
    public static Week week(LocalDate to, Optional<LocalDate> historyFrom, Collection<Spent> payments, boolean complete) {
        LocalDate from = to.minusDays(DAYS - 1L);
        int history = 0;
        while (history < USUAL_WEEKS && historyFrom.isPresent() && !from.minusWeeks(history + 1L).isBefore(historyFrom.get())) {
            history++;
        }
        int weeks = history < LEAST_WEEKS ? 0 : history;
        LocalDate usualFrom = from.minusWeeks(weeks);
        List<Spent> now = payments.stream().filter(spent -> !spent.on().isBefore(from) && !spent.on().isAfter(to)).toList();
        List<Spent> before = payments.stream().filter(spent -> !spent.on().isBefore(usualFrom) && spent.on().isBefore(from)).toList();
        long total = sum(now);
        if (weeks == 0) {
            return new Week(from, to, 0, total, OptionalLong.empty(), Optional.empty(), complete);
        }
        return new Week(from, to, weeks, total, OptionalLong.of(MonthlyReview.average(sum(before), weeks)), above(now, before, weeks), complete);
    }

    private static Optional<Above> above(List<Spent> now, List<Spent> before, int weeks) {
        Map<Long, Long> perCategory = differences(now, before, weeks, Spent::categoryId);
        Optional<Map.Entry<Long, Long>> furthest = perCategory.entrySet().stream().filter(entry -> entry.getKey() != null && entry.getValue() >= NAMED_FROM_CENTS)
                .min(Comparator.comparingLong((Map.Entry<Long, Long> entry) -> entry.getValue()).reversed().thenComparing(Map.Entry::getKey));
        return furthest.map(entry -> {
            Map<String, Long> perPayee = differences(of(now, entry.getKey()), of(before, entry.getKey()), weeks, Spent::payee);
            Optional<String> payee = perPayee.entrySet().stream().filter(one -> !one.getKey().isEmpty() && Math.multiplyExact(one.getValue(), 2L) >= entry.getValue())
                    .min(Comparator.comparingLong((Map.Entry<String, Long> one) -> one.getValue()).reversed().thenComparing(Map.Entry::getKey)).map(Map.Entry::getKey);
            return new Above(entry.getKey(), entry.getValue(), payee);
        });
    }

    private static List<Spent> of(List<Spent> payments, Long categoryId) {
        return payments.stream().filter(spent -> Objects.equals(spent.categoryId(), categoryId)).toList();
    }

    /** What was spent now minus the average week before, per key. */
    private static <K> Map<K, Long> differences(List<Spent> now, List<Spent> before, int weeks, Function<Spent, K> key) {
        Map<K, Long> earlier = perKey(before, key);
        Map<K, Long> differences = perKey(now, key);
        earlier.forEach((of, cents) -> differences.merge(of, Math.negateExact(MonthlyReview.average(cents, weeks)), Math::addExact));
        return differences;
    }

    private static <K> Map<K, Long> perKey(List<Spent> payments, Function<Spent, K> key) {
        Map<K, Long> cents = new HashMap<>();
        payments.forEach(spent -> cents.merge(key.apply(spent), spent.cents(), Math::addExact));
        return cents;
    }

    private static long sum(List<Spent> payments) {
        return payments.stream().mapToLong(Spent::cents).reduce(0L, Math::addExact);
    }

    /** How much a category was used: its payments this month, and how many of the earlier months had spending in it. */
    public record Use(int payments, int earlierMonths) {
    }

    /** A category that runs well above its usual this month: what was spent so far and what usually is by the same day. */
    public record High(long categoryId, String name, long spentCents, long usualCents) {

        public long aboveCents() {
            return Math.subtractExact(spentCents, usualCents);
        }
    }

    /**
     * The categories that run well above their usual in the running month, the furthest above first. All of these must hold, so that one early or large
     * payment, or a category that is new, does not count: what {@code sensitivity} asks for, and {@value #HIGH_MONTHS} earlier months with spending.
     *
     * @param soFar the running month against the same part of the months before it
     * @param usualMonth the average whole month per category; a category that is not in it has none
     */
    public static List<High> high(MonthlyReview.Spending soFar, Map<Long, Long> usualMonth, Map<Long, Use> use, Sensitivity sensitivity) {
        List<High> high = new ArrayList<>();
        for (MonthlyReview.Line line : soFar.lines()) {
            Use used = use.getOrDefault(line.categoryId(), new Use(0, 0));
            long difference = line.differenceCents().orElse(0);
            if (line.archived() || line.averageCents().isEmpty() || used.earlierMonths() < HIGH_MONTHS) {
                continue;
            }
            if (sensitivity.high(difference, line.averageCents().getAsLong(), usualMonth.getOrDefault(line.categoryId(), 0L), used.payments())) {
                high.add(new High(line.categoryId(), line.name(), line.spentCents(), line.averageCents().getAsLong()));
            }
        }
        high.sort(Comparator.comparingLong(High::aboveCents).reversed().thenComparingLong(High::categoryId));
        return List.copyOf(high);
    }
}
