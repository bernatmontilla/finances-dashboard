package finances.web;

import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import finances.money.Money;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * A line over time drawn on the server as inline SVG (issue #123): what the template needs to draw one step line, and nothing
 * about accounts. The x axis is the day (the view box is as wide as the series is long), the y axis runs from 0 (the highest value)
 * to 100 (the lowest) and is worked out in {@code long} only: the scale decides how it is drawn, never what an amount is. The
 * figures are text in the caption, so the picture itself is hidden from a screen reader. No style attribute, no script and no
 * reference to anything outside the page.
 *
 * @param paths one path (SVG {@code d} data) per continuous segment: a gap is a break between two paths, never a zero
 * @param width the width of the view box, in days (1 or more)
 * @param zeroY the y of the line for zero when the values cross it, else -1
 * @param putInPaths the second line, the amount put in (issue #124), drawn on the same scale; empty when there is none
 * @param owed whether the figures are an amount owed (drawn in the colour of debts)
 * @param points the values of the line as rows (issue #306): the Details table under the chart, and the texts the local script shows
 *        on hover and focus; oldest first
 * @param mark one marked day (issue #312: the lowest day of the forecast), or null
 */
public record LineChart(List<String> paths, List<String> putInPaths, int width, int zeroY, String first, String last, String lowest,
        String highest, boolean owed, List<Point> points, Mark mark) {

    /**
     * A marked day on the same scale as the line: {@code x} is the day counted from the first day and {@code y} the height of its value
     * (0 to 100, as the paths); the date and the amount are text for the caption.
     */
    public record Mark(int x, int y, String date, String amount, boolean negative) {
    }

    /**
     * One row of the values of a chart: the value that stands from {@code date} on, until the next row. A step line has a row for each
     * change and for the first day of each break.
     *
     * @param x the day, counted from the first day of the chart (the unit of the path data)
     * @param date the day, ISO
     * @param value the formatted value of the line, or null in a break (no current balance: never zero)
     * @param putIn the formatted amount put in on that day, or null when the chart has none then
     */
    public record Point(int x, String date, String value, String putIn) {
    }

    /** The y of the middle: a line that never changes has no scale. */
    static final int MIDDLE = 50;
    private static final int SHIFT = 7;

    public LineChart {
        paths = List.copyOf(paths);
        putInPaths = List.copyOf(putInPaths);
        points = List.copyOf(points);
    }

    public boolean hasPutIn() {
        return !putInPaths.isEmpty();
    }

    public String viewBox() {
        return "0 0 " + width + " 100";
    }

    public boolean hasMark() {
        return mark != null;
    }

    public boolean hasZeroLine() {
        return zeroY >= 0;
    }

    /**
     * Draws the segments. Empty when there is nothing to draw, or when the values are so far apart that their range does not fit a
     * {@code long} (refused rather than drawn wrong).
     */
    public static Optional<LineChart> of(List<Segment> segments, boolean owed) {
        return of(segments, List.of(), owed);
    }

    /**
     * Draws the segments and, on the same scale, a second line (the amount put in, issue #124): the days run from the earliest start to
     * the latest end of both, and the highest and lowest figure are the extremes of both lines. The second line alone is never drawn.
     */
    public static Optional<LineChart> of(List<Segment> segments, List<Segment> putIn, boolean owed) {
        return of(segments, putIn, owed, null, 0L);
    }

    /** Draws one line and marks {@code markDay} on it, at {@code markCents} (issue #312). The day must lie inside the line. */
    public static Optional<LineChart> of(List<Segment> segments, boolean owed, LocalDate markDay, long markCents) {
        return of(segments, List.of(), owed, markDay, markCents);
    }

    private static Optional<LineChart> of(List<Segment> segments, List<Segment> putIn, boolean owed, LocalDate markDay, long markCents) {
        if (segments.isEmpty()) {
            return Optional.empty();
        }
        List<Segment> every = new ArrayList<>(segments);
        every.addAll(putIn);
        LocalDate first = every.stream().map(Segment::from).min(LocalDate::compareTo).orElseThrow();
        LocalDate last = every.stream().map(Segment::to).max(LocalDate::compareTo).orElseThrow();
        long lowest = Long.MAX_VALUE;
        long highest = Long.MIN_VALUE;
        for (Segment segment : every) {
            for (Step step : segment.steps()) {
                lowest = Math.min(lowest, step.cents());
                highest = Math.max(highest, step.cents());
            }
        }
        long range;
        try {
            range = Math.subtractExact(highest, lowest);
        } catch (ArithmeticException e) {
            return Optional.empty();
        }
        int width = (int) Math.max(1, ChronoUnit.DAYS.between(first, last));
        int zero = lowest < 0 && highest > 0 ? y(0, highest, range) : -1;
        Mark mark = markDay == null ? null : new Mark((int) ChronoUnit.DAYS.between(first, markDay), y(markCents, highest, range),
                markDay.toString(), Money.eur(markCents).format(), markCents < 0);
        return Optional.of(new LineChart(paths(segments, first, highest, range), paths(putIn, first, highest, range), width, zero,
                first.toString(), last.toString(), Money.eur(lowest).format(), Money.eur(highest).format(), owed,
                points(segments, putIn, first, last), mark));
    }

    /** The rows of the Details table: no arithmetic on amounts, only which step stands on a day. */
    private static List<Point> points(List<Segment> segments, List<Segment> putIn, LocalDate first, LocalDate last) {
        TreeSet<LocalDate> days = new TreeSet<>();
        for (Segment segment : segments) {
            segment.steps().forEach(step -> days.add(step.from()));
            LocalDate after = segment.to().plusDays(1);
            if (!after.isAfter(last) && standing(segments, after).isEmpty()) {
                days.add(after);
            }
        }
        for (Segment segment : putIn) {
            segment.steps().forEach(step -> days.add(step.from()));
        }
        List<Point> points = new ArrayList<>();
        for (LocalDate day : days) {
            points.add(new Point((int) ChronoUnit.DAYS.between(first, day), day.toString(),
                    standing(segments, day).map(cents -> Money.eur(cents).format()).orElse(null),
                    standing(putIn, day).map(cents -> Money.eur(cents).format()).orElse(null)));
        }
        return points;
    }

    /** The value of the step that stands on a day: the last step that has started, in the segment that covers the day. */
    private static Optional<Long> standing(List<Segment> segments, LocalDate day) {
        for (Segment segment : segments) {
            if (!day.isBefore(segment.from()) && !day.isAfter(segment.to())) {
                Long found = null;
                for (Step step : segment.steps()) {
                    if (!step.from().isAfter(day)) {
                        found = step.cents();
                    }
                }
                return Optional.ofNullable(found);
            }
        }
        return Optional.empty();
    }

    private static List<String> paths(List<Segment> segments, LocalDate first, long highest, long range) {
        List<String> paths = new ArrayList<>();
        for (Segment segment : segments) {
            StringBuilder path = new StringBuilder();
            for (Step step : segment.steps()) {
                int y = y(step.cents(), highest, range);
                if (path.isEmpty()) {
                    path.append("M").append(ChronoUnit.DAYS.between(first, step.from())).append(' ').append(y);
                } else {
                    path.append("V").append(y);
                }
                path.append("H").append(ChronoUnit.DAYS.between(first, step.to()));
            }
            paths.add(path.toString());
        }
        return paths;
    }

    /** 0 for the highest value, 100 for the lowest, 50 for everything when there is no range; integer arithmetic that cannot wrap. */
    private static int y(long cents, long highest, long range) {
        if (range == 0) {
            return MIDDLE;
        }
        long distance = highest - cents; // between 0 and range: it fits, the range was checked
        long scaled;
        try {
            scaled = Math.multiplyExact(distance, 100L) / range;
        } catch (ArithmeticException e) {
            // Amounts of this size are no real balance; keep the picture right with a coarser scale instead of wrapping.
            scaled = Math.multiplyExact(distance >> SHIFT, 100L) / Math.max(1, range >> SHIFT);
        }
        return (int) Math.max(0, Math.min(100, scaled));
    }
}
