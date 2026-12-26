package finances.money;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The forecast of the private balance (issue #122), and the only place where it is worked out. It is an estimate, never a stored figure:
 * it takes a start balance and the dated events somebody collected (income, fixed costs, reservations, everyday spending) and walks the
 * days, with every event of a day applied together, so a balance is the balance at the end of that day.
 *
 * <p>Pure rules on plain values: no clock, no database, no web layer, and no knowledge of where an event comes from (when something
 * is due is {@link ChargeSchedule}'s to say, collected by the caller). An event dated before the start counts on the start day. Sums
 * are exact: an amount that does not fit is {@link Status#TOO_LARGE}, not a wrapped-around figure. Nothing here logs.
 */
public final class Forecast {

    private Forecast() {
    }

    /** What an event is, in the order a day lists them. */
    public enum Kind {
        INCOME, FIXED_COST, RESERVATION, BUDGET, AVERAGE, TRANSFER_IN
    }

    /**
     * One dated change of the balance: {@code amount} is signed (money in is positive). {@code late} says that its date has passed and it
     * was moved to the start day because nothing says it happened.
     */
    public record Event(LocalDate date, Kind kind, String label, Money amount, boolean late) {
        public Event {
            Objects.requireNonNull(date, "date");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(amount, "amount");
        }
    }

    /**
     * An open reservation that holds money back from the balance until its due date (issue #209): the same four facts {@link Reserving}
     * works from. On the due date the reservation leaves the balance as an event and stops holding, so a hold counts only on days before it.
     */
    public record Hold(Money amount, LocalDate due, LocalDate anchor, Money anchorAmount) {
        public Hold {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(due, "due");
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(anchorAmount, "anchorAmount");
        }

        /** What this hold keeps back at the end of {@code day}: nothing on or after the due date. */
        Money on(LocalDate day) {
            return day.isBefore(due) ? Reserving.reservedOn(amount, due, anchor, anchorAmount, day) : Money.zero();
        }
    }

    /** What a period shows of its events: everyday spending of one category is one line for the whole period, the rest one line each. */
    public record Line(LocalDate date, Kind kind, String label, Money amount, boolean late) {
    }

    /** A balance on a day. */
    public record Point(LocalDate date, Money amount) {
    }

    /** One stretch of days: it ends on {@code end}, starts with the balance that the one before ended with, and lists what changed it. */
    public record Period(LocalDate end, Money start, Money balance, Money free, List<Event> events, List<Line> lines) {
        public Period {
            events = List.copyOf(events);
            lines = List.copyOf(lines);
        }
    }

    /** Whether a forecast could be worked out. */
    public enum Status {
        OK, TOO_LARGE
    }

    /**
     * The periods, and the lowest balance of any day from the start on (the start balance included); both empty on {@code TOO_LARGE}.
     * {@code days} is the end-of-day balance of every day from the start to the last period end (issue #312), empty on {@code TOO_LARGE}.
     * {@code freeLowest} and {@code freeDays} are the same for <i>Private free to spend</i>: the balance minus what the open reservations hold
     * back on that day (issue #209); {@code freeLowest} is null on {@code TOO_LARGE}.
     */
    public record Result(Status status, List<Period> periods, Point lowest, List<Point> days, Point freeLowest, List<Point> freeDays) {
        public Result {
            periods = List.copyOf(periods);
            days = List.copyOf(days);
            freeDays = List.copyOf(freeDays);
        }

        /**
         * The days as a step line for a chart: first a step of no width that stands for the start balance (so the start is inside the
         * drawn range even when an event on the first day changes it at once), then one step for each run of equal end-of-day balances.
         * Null when there are no days. Its lowest value is always {@link #lowest()}.
         */
        public BalanceSeries.Segment segment() {
            if (days.isEmpty()) {
                return null;
            }
            List<BalanceSeries.Step> steps = new ArrayList<>();
            steps.add(new BalanceSeries.Step(days.getFirst().date(), days.getFirst().date(), periods.getFirst().start().cents()));
            int i = 0;
            while (i < days.size()) {
                int j = i;
                while (j + 1 < days.size() && days.get(j + 1).amount().cents() == days.get(i).amount().cents()) {
                    j++;
                }
                // A step ends on the day the next one starts, as in BalanceSeries.of: the new balance replaces the old on its day.
                LocalDate end = days.get(Math.min(j + 1, days.size() - 1)).date();
                steps.add(new BalanceSeries.Step(days.get(i).date(), end, days.get(i).amount().cents()));
                i = j + 1;
            }
            return new BalanceSeries.Segment(steps);
        }

        public boolean shown() {
            return status == Status.OK;
        }

        /** The period that holds a day: the first one that ends on or after it. */
        public Period periodOf(LocalDate day) {
            return periods.stream().filter(p -> !p.end().isBefore(day)).findFirst().orElse(periods.getLast());
        }
    }

    /**
     * Works the forecast out. {@code ends} are the last days of the periods, ascending, the first not before {@code from}; the walk stops
     * at the last one. A tie for the lowest balance goes to the earliest day.
     */
    public static Result of(LocalDate from, Money start, List<Event> events, List<LocalDate> ends) {
        return of(from, start, events, ends, List.of());
    }

    /** The same with the reservations that hold money back, so that the free-to-spend figure of every day is worked out too (issue #209). */
    public static Result of(LocalDate from, Money start, List<Event> events, List<LocalDate> ends, List<Hold> holds) {
        if (ends.isEmpty() || ends.getFirst().isBefore(from)) {
            throw new IllegalArgumentException("A forecast needs period ends that are not before its start.");
        }
        try {
            return walk(from, start, events, ends, holds);
        } catch (ArithmeticException | AmountFormatException e) {
            return new Result(Status.TOO_LARGE, List.of(), null, List.of(), null, List.of());
        }
    }

    private static Result walk(LocalDate from, Money start, List<Event> events, List<LocalDate> ends, List<Hold> holds) {
        LocalDate last = ends.getLast();
        Map<LocalDate, List<Event>> byDay = new LinkedHashMap<>();
        for (Event event : events.stream().sorted(Comparator.comparing(Event::date)).toList()) {
            LocalDate day = event.date().isBefore(from) ? from : event.date();
            if (!day.isAfter(last)) {
                byDay.computeIfAbsent(day, d -> new ArrayList<>()).add(event);
            }
        }
        long balance = start.cents();
        Point lowest = new Point(from, start);
        Point freeLowest = null;
        List<Point> freeDays = new ArrayList<>();
        List<Period> periods = new ArrayList<>();
        List<Point> days = new ArrayList<>();
        long periodStart = balance;
        List<Event> inPeriod = new ArrayList<>();
        int next = 0;
        for (LocalDate day = from; !day.isAfter(last); day = day.plusDays(1)) {
            for (Event event : byDay.getOrDefault(day, List.of())) {
                balance = Math.addExact(balance, event.amount().cents());
                inPeriod.add(event);
            }
            if (balance < lowest.amount().cents()) {
                lowest = new Point(day, Money.ofCents(balance));
            }
            days.add(new Point(day, Money.ofCents(balance)));
            long held = 0;
            for (Hold hold : holds) {
                held = Math.addExact(held, hold.on(day).cents());
            }
            Point free = new Point(day, Money.ofCents(Math.subtractExact(balance, held)));
            freeDays.add(free);
            if (freeLowest == null || free.amount().cents() < freeLowest.amount().cents()) {
                freeLowest = free;
            }
            if (day.equals(ends.get(next))) {
                periods.add(new Period(day, Money.ofCents(periodStart), Money.ofCents(balance), free.amount(), inPeriod, lines(inPeriod)));
                periodStart = balance;
                inPeriod = new ArrayList<>();
                while (next < ends.size() && !ends.get(next).isAfter(day)) {
                    next++;
                }
            }
        }
        return new Result(Status.OK, periods, lowest, days, freeLowest, freeDays);
    }

    /**
     * One line per event, but the everyday spending of one category is one line for the period, dated by its first day: a budget's and
     * the average of a category without one (issue #207), each its own line even under the same name.
     */
    private static List<Line> lines(List<Event> events) {
        List<Line> lines = new ArrayList<>();
        Map<Kind, Map<String, Integer>> spreadLine = new java.util.EnumMap<>(Kind.class);
        for (Event event : events) {
            if (event.kind() != Kind.BUDGET && event.kind() != Kind.AVERAGE) {
                lines.add(new Line(event.date(), event.kind(), event.label(), event.amount(), event.late()));
                continue;
            }
            Map<String, Integer> byLabel = spreadLine.computeIfAbsent(event.kind(), k -> new LinkedHashMap<>());
            Integer at = byLabel.get(event.label());
            if (at == null) {
                byLabel.put(event.label(), lines.size());
                lines.add(new Line(event.date(), event.kind(), event.label(), event.amount(), false));
            } else {
                Line line = lines.get(at);
                lines.set(at, new Line(line.date(), line.kind(), line.label(),
                        Money.ofCents(Math.addExact(line.amount().cents(), event.amount().cents())), false));
            }
        }
        lines.sort(Comparator.comparing(Line::date).thenComparing(Line::kind).thenComparing(Line::label, String.CASE_INSENSITIVE_ORDER));
        return lines;
    }

    /**
     * Splits {@code total} (not negative) over the days {@code from} to {@code to}, both included, in whole cents: day {@code i} gets
     * {@code floor(total * (i + 1) / n) - floor(total * i / n)}, so the parts add up to the total exactly, whatever {@code n} is.
     * Empty when {@code to} is before {@code from}.
     */
    public static List<Money> spreadDaily(Money total, LocalDate from, LocalDate to) {
        if (total.isNegative()) {
            throw new IllegalArgumentException("Only an amount that is not negative can be spread.");
        }
        long days = from.until(to, java.time.temporal.ChronoUnit.DAYS) + 1;
        List<Money> parts = new ArrayList<>();
        for (long i = 0; i < days; i++) {
            long upTo = Math.floorDiv(Math.multiplyExact(total.cents(), i + 1), days);
            long before = Math.floorDiv(Math.multiplyExact(total.cents(), i), days);
            parts.add(Money.ofCents(upTo - before));
        }
        return parts;
    }
}
