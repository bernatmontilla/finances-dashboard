package finances.money;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * The balance of an account over time as a step line with honest gaps (issue #123). Pure rules on plain values: no clock, no
 * database, no web layer. A balance stays what it was until the next one is known, but only for as long as it would still count as
 * fresh ({@link Freshness#byHand}: exactly the limit is still a line, one day more is a break). A stretch without a balance is a
 * gap and never a zero: nothing is drawn there.
 */
public final class BalanceSeries {

    private BalanceSeries() {
    }

    /** The balance of one day, in whole cents. */
    public record DayValue(LocalDate day, long cents) {
    }

    /** {@code cents} stood from {@code from} to {@code to}, both days included in the line. */
    public record Step(LocalDate from, LocalDate to, long cents) {
    }

    /** Steps that follow each other without a break: each one starts on the day the previous one ends. */
    public record Segment(List<Step> steps) {

        public Segment {
            steps = List.copyOf(steps);
        }

        public LocalDate from() {
            return steps.getFirst().from();
        }

        public LocalDate to() {
            return steps.getLast().to();
        }
    }

    /**
     * Carries each value forward until the next one, or for {@code limitDays} days when the next one is further away (the line then
     * breaks); the last value is carried to {@code today}, or for {@code limitDays} days when that is sooner.
     *
     * @param values one value per day, oldest first, each day once
     * @param limitDays how many days a balance counts as current (1 or more)
     */
    public static List<Segment> of(List<DayValue> values, LocalDate today, int limitDays) {
        if (limitDays < 1) {
            throw new IllegalArgumentException("The limit is 1 day or more.");
        }
        List<Segment> segments = new ArrayList<>();
        List<Step> open = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            DayValue value = values.get(i);
            if (i > 0 && !value.day().isAfter(values.get(i - 1).day())) {
                throw new IllegalArgumentException("The days must be in order, each one once.");
            }
            boolean last = i == values.size() - 1;
            LocalDate carriedTo = value.day().plusDays(limitDays);
            LocalDate end;
            boolean continues;
            if (last) {
                end = today.isBefore(carriedTo) ? today : carriedTo;
                if (end.isBefore(value.day())) {
                    end = value.day();
                }
                continues = false;
            } else {
                LocalDate next = values.get(i + 1).day();
                continues = ChronoUnit.DAYS.between(value.day(), next) <= limitDays;
                end = continues ? next : carriedTo;
            }
            open.add(new Step(value.day(), end, value.cents()));
            if (!continues) {
                segments.add(new Segment(open));
                open = new ArrayList<>();
            }
        }
        return segments;
    }

    /** What the line shows on {@code day}: of the steps that cover it, the one that starts last (a new balance replaces the old on its day). */
    public static OptionalLong valueOn(List<Segment> segments, LocalDate day) {
        Step found = null;
        for (Segment segment : segments) {
            for (Step step : segment.steps()) {
                if (!day.isBefore(step.from()) && !day.isAfter(step.to()) && (found == null || step.from().isAfter(found.from()))) {
                    found = step;
                }
            }
        }
        return found == null ? OptionalLong.empty() : OptionalLong.of(found.cents());
    }
}
