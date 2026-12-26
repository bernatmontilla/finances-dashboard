package finances.money;

import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * Net worth (issue #265): what the owner has in current, savings and investment accounts minus what is owed on debt accounts. Pure rules
 * on plain values (no clock, no database, no web layer), {@code long} cents with {@code Math.*Exact}. A debt balance is the positive
 * amount owed (decision 7); it is always subtracted, never added. The business may count with one amount, Business available, instead of the
 * balances of its accounts ({@link #AVAILABLE}): which of the two is the caller's choice, never both. An unknown balance is never zero: the figures it would feed have no
 * value, and a sum that does not fit in a {@code long} is "too large", never a wrapped number.
 */
public final class NetWorth {

    /** The {@link Item#kind()} of Business available, which is not an account. */
    public static final String AVAILABLE = "available";

    /** The kinds of account, and Business available, in the order they are shown. */
    public static final List<String> KINDS = List.of("current", "savings", "investment", AVAILABLE, "debt");

    /** The scopes in the order they are shown. */
    public static final List<String> SCOPES = List.of("private", "business");

    private NetWorth() {
    }

    /** One counted account: {@code cents} is empty while it has no balance. {@code kind} and {@code scope} are the codes of the account. */
    public record Item(long id, String name, String kind, String scope, boolean debt, OptionalLong cents) {
    }

    /** Whether a figure is there, and if not why. */
    public enum Status {
        KNOWN, UNKNOWN, TOO_LARGE
    }

    /** One figure: {@code cents} is meaningful only when {@code status} is {@link Status#KNOWN}. */
    public record Figure(Status status, long cents) {

        public boolean known() {
            return status == Status.KNOWN;
        }
    }

    /** A part of net worth. For a kind part, {@code cents} is the sum of the balances (the amount owed, for debt); for a scope part, assets minus debt. */
    public record Part(String key, Figure figure) {
    }

    /**
     * Today: the total, the parts per kind and per scope (only those with something counted), and the names of the accounts without a balance.
     * Business available has no name here: when it is unknown its own part says so.
     */
    public record Today(Figure total, List<Part> kinds, List<Part> scopes, List<String> unknown) {

        public Today {
            kinds = List.copyOf(kinds);
            scopes = List.copyOf(scopes);
            unknown = List.copyOf(unknown);
        }
    }

    /** The newest balance of each counted account added up. */
    public static Today today(List<Item> items) {
        List<Part> kinds = new ArrayList<>();
        for (String kind : KINDS) {
            List<Item> of = items.stream().filter(item -> item.kind().equals(kind)).toList();
            if (!of.isEmpty()) {
                kinds.add(new Part(kind, sum(of, false)));
            }
        }
        List<Part> scopes = new ArrayList<>();
        for (String scope : SCOPES) {
            List<Item> of = items.stream().filter(item -> item.scope().equals(scope)).toList();
            if (!of.isEmpty()) {
                scopes.add(new Part(scope, sum(of, true)));
            }
        }
        List<String> unknown = items.stream().filter(item -> item.cents().isEmpty() && !item.kind().equals(AVAILABLE)).map(Item::name).toList();
        return new Today(sum(items, true), kinds, scopes, unknown);
    }

    /** The sum of the items; with {@code signed} a debt is subtracted, else every balance is added as it is. */
    private static Figure sum(List<Item> items, boolean signed) {
        if (items.stream().anyMatch(item -> item.cents().isEmpty())) {
            return new Figure(Status.UNKNOWN, 0);
        }
        long total = 0;
        try {
            for (Item item : items) {
                long cents = item.cents().getAsLong();
                total = signed && item.debt() ? Math.subtractExact(total, cents) : Math.addExact(total, cents);
            }
        } catch (ArithmeticException e) {
            return new Figure(Status.TOO_LARGE, 0);
        }
        return new Figure(Status.KNOWN, total);
    }

    /**
     * One account's line over time ({@link BalanceSeries#of}) and whether it is a debt. {@code until} is the day an archived account was
     * archived (issue #328): it counts on the days before it and not on or after it, as today's figure does not count it. Null for an
     * account in use. {@code since} is the first day the line counts at all, for Business available, which takes the place of the accounts that
     * have that day as their {@code until}: before it the line is not missing, it is not counted. Null for a line that always counts.
     */
    public record Line(boolean debt, List<Segment> segments, LocalDate since, LocalDate until) {

        public Line {
            segments = List.copyOf(segments);
        }

        public Line(boolean debt, List<Segment> segments, LocalDate until) {
            this(debt, segments, null, until);
        }

        public Line(boolean debt, List<Segment> segments) {
            this(debt, segments, null, null);
        }

        /** Whether the line has a value on a day it counts. A line that stopped counting before its first value never was part of a figure. */
        private boolean everCounted() {
            return segments.stream().anyMatch(segment -> !segment.steps().isEmpty() && (until == null || segment.from().isBefore(until)));
        }

        private boolean countsOn(LocalDate day) {
            return (since == null || !day.isBefore(since)) && (until == null || day.isBefore(until));
        }
    }

    /** Net worth over time: the continuous stretches, and how many days had a value for every account. */
    public record History(List<Segment> segments, int completeDays) {

        public History {
            segments = List.copyOf(segments);
        }
    }

    /**
     * Net worth day by day. A day is complete only when every line has a value on it (a new balance replaces the old on its own day, as
     * {@link BalanceSeries#valueOn} says); otherwise the day is a break in the line, never zero, and so is a day whose sum does not fit in
     * a {@code long}. One pass over the days, each line walked with a cursor over its steps, so a long daily history stays cheap.
     */
    public static History overTime(List<Line> given) {
        // An archived account that never had a balance was never part of any day's figure: it is left out. An account in use without one makes
        // every day unknown, as before.
        List<Line> lines = given.stream().filter(line -> line.until() == null || line.everCounted()).toList();
        List<List<Step>> steps = lines.stream().map(line -> line.segments().stream().flatMap(segment -> segment.steps().stream()).toList()).toList();
        if (lines.isEmpty() || steps.stream().anyMatch(List::isEmpty) || lines.stream().allMatch(line -> line.until() != null)) {
            return new History(List.of(), 0);
        }
        // A line with a first day does not hold the start back: before that day it does not count.
        LocalDate from = java.util.stream.IntStream.range(0, lines.size()).filter(i -> lines.get(i).since() == null).mapToObj(i -> steps.get(i).getFirst().from())
                .max(LocalDate::compareTo).orElseGet(() -> steps.getFirst().getFirst().from());
        // The last day is the earliest end of an account in use: an archived account stops counting, it does not end the line.
        LocalDate to = java.util.stream.IntStream.range(0, lines.size()).filter(i -> lines.get(i).until() == null)
                .mapToObj(i -> steps.get(i).getLast().to()).min(LocalDate::compareTo).orElseThrow();
        int[] cursor = new int[lines.size()];
        List<Segment> segments = new ArrayList<>();
        List<Step> open = new ArrayList<>();
        LocalDate stepFrom = null;
        long stepCents = 0;
        LocalDate previous = null;
        int complete = 0;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            OptionalLong value = valueOn(lines, steps, cursor, day);
            if (value.isEmpty()) {
                if (stepFrom != null) {
                    open.add(new Step(stepFrom, previous, stepCents));
                    segments.add(new Segment(open));
                    open = new ArrayList<>();
                    stepFrom = null;
                }
                continue;
            }
            complete++;
            if (stepFrom == null) {
                stepFrom = day;
                stepCents = value.getAsLong();
            } else if (value.getAsLong() != stepCents) {
                open.add(new Step(stepFrom, day, stepCents)); // the next step starts on the day this one ends
                stepFrom = day;
                stepCents = value.getAsLong();
            }
            previous = day;
        }
        if (stepFrom != null) {
            open.add(new Step(stepFrom, previous, stepCents));
            segments.add(new Segment(open));
        }
        return new History(segments, complete);
    }

    /** The net worth of {@code day} (days are asked in order), empty when a line has no value then or the sum does not fit. */
    private static OptionalLong valueOn(List<Line> lines, List<List<Step>> steps, int[] cursor, LocalDate day) {
        long total = 0;
        boolean complete = true;
        boolean fits = true;
        boolean any = false;
        for (int i = 0; i < lines.size(); i++) {
            List<Step> own = steps.get(i);
            while (cursor[i] + 1 < own.size() && !own.get(cursor[i] + 1).from().isAfter(day)) {
                cursor[i]++; // of the steps that have started, the one that starts last
            }
            if (!lines.get(i).countsOn(day)) {
                continue;
            }
            any = true;
            Step step = own.get(cursor[i]);
            if (day.isBefore(step.from()) || day.isAfter(step.to())) {
                complete = false;
                continue;
            }
            try {
                total = lines.get(i).debt() ? Math.subtractExact(total, step.cents()) : Math.addExact(total, step.cents());
            } catch (ArithmeticException e) {
                fits = false;
            }
        }
        return any && complete && fits ? OptionalLong.of(total) : OptionalLong.empty();
    }
}
