package finances.web;

import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.LongFunction;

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
 * @param thinnedBefore the day before which the table has one row per month instead of one per change (issue #374), or null when every row is there
 * @param second what the second line is, for the words of the caption and the table: {@value #PUT_IN} (the default), {@value #RESERVED}
 *        (issue #277: the gross balance as the line and what was held back as the second one) {@value #AVAILABLE_RESERVED} (issue #598:
 *        Business available as the line and the reserved amount it used as the second one) or {@value #PRIVATE_FREE_RESERVED} (issue #666: the
 *        same for Private free to spend)
 * @param scaleTop the value at the top edge of the picture, for the labels beside it: the highest of both lines, so not always {@code highest}
 * @param scaleBottom the value at the bottom edge, the lowest of both lines
 */
public record LineChart(List<String> paths, List<String> putInPaths, int width, int zeroY, String first, String last, String lowest,
        String highest, boolean owed, List<Point> points, Mark mark, String thinnedBefore, String second,
        String scaleTop, String scaleBottom) {

    public static final String PUT_IN = "putIn";
    public static final String RESERVED = "reserved";
    public static final String AVAILABLE_RESERVED = "availableReserved";
    public static final String PRIVATE_FREE_RESERVED = "privateFreeReserved";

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

    /** Whether the second line is what was held back (issues #277, #598 and #666) and not the amount put in. */
    public boolean secondIsReserved() {
        return RESERVED.equals(second) || AVAILABLE_RESERVED.equals(second) || PRIVATE_FREE_RESERVED.equals(second);
    }

    /** Whether the line is Business available and the second line the reserved amount it used (issue #598): the caption says so in its own words. */
    public boolean secondIsReservedOfAvailable() {
        return AVAILABLE_RESERVED.equals(second);
    }

    /** Whether the line is Private free to spend and the second line the reserved amount it used (issue #666): the caption says so in its own words. */
    public boolean secondIsReservedOfPrivateFree() {
        return PRIVATE_FREE_RESERVED.equals(second);
    }

    public boolean hasPutIn() {
        return !putInPaths.isEmpty();
    }

    /** Whether the edges of the picture have two values to name; a line that never changes is drawn in the middle. */
    public boolean hasScale() {
        return !scaleTop.equals(scaleBottom);
    }

    public String viewBox() {
        return "0 0 " + width + " 100";
    }

    public boolean isThinned() {
        return thinnedBefore != null;
    }

    public boolean hasMark() {
        return mark != null;
    }

    /** An amount for the caption, a sentence: its minus sign stays on the line of the amount (issue #871). */
    public String inText(String amount) {
        return Money.inText(amount);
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
     * the latest end of both and the scale covers both, but the caption's highest and lowest figure are those of the solid line only (issue #707).
     * The second line alone is never drawn.
     */
    public static Optional<LineChart> of(List<Segment> segments, List<Segment> putIn, boolean owed) {
        return of(segments, putIn, owed, null, 0L);
    }

    /** Draws one line and marks {@code markDay} on it, at {@code markCents} (issue #312). The day must lie inside the line. */
    public static Optional<LineChart> of(List<Segment> segments, boolean owed, LocalDate markDay, long markCents) {
        return of(segments, List.of(), owed, markDay, markCents);
    }

    /**
     * Draws the gross balance as the line and what was held back on the same scale (issue #277); the second line alone is never drawn. The
     * words of the caption and the table say "reserved", not "put in". The caption's lowest and highest are those of the gross line (issue #707).
     */
    public static Optional<LineChart> ofGrossAndReserved(List<Segment> gross, List<Segment> reserved) {
        return of(gross, reserved, false, null, 0L, cents -> Money.ofCents(cents).format(), RESERVED);
    }

    /**
     * Draws Business available as the line and the reserved amount it used on the same scale (issue #598); the second line alone is never
     * drawn. The caption says "Business available" and "reserved", not "gross balance". Both lines share one scale, but the caption's lowest and
     * highest are those of the solid line only (issue #705, the rule of every history chart since #707).
     */
    public static Optional<LineChart> ofAvailableAndReserved(List<Segment> available, List<Segment> reserved) {
        return of(available, reserved, false, null, 0L, cents -> Money.ofCents(cents).format(), AVAILABLE_RESERVED);
    }

    /**
     * Draws Private free to spend as the line and the reserved amount it used on the same scale (issue #666), as {@link #ofAvailableAndReserved}
     * does for Business available; the caption names Private free to spend, and its lowest and highest are those of the solid line only (issue #705).
     */
    public static Optional<LineChart> ofPrivateFreeAndReserved(List<Segment> free, List<Segment> reserved) {
        return of(free, reserved, false, null, 0L, cents -> Money.ofCents(cents).format(), PRIVATE_FREE_RESERVED);
    }

    /**
     * Draws one line of plain numbers (issue #294: months of runway in tenths): the same chart, with {@code format} turning a value into its
     * text for the caption and the table instead of an amount of money. The unit is said by the page, never by this class.
     */
    public static Optional<LineChart> ofNumbers(List<Segment> segments, LongFunction<String> format) {
        return of(segments, List.of(), false, null, 0L, format, PUT_IN);
    }

    private static Optional<LineChart> of(List<Segment> segments, List<Segment> putIn, boolean owed, LocalDate markDay, long markCents) {
        return of(segments, putIn, owed, markDay, markCents, cents -> Money.ofCents(cents).format(), PUT_IN);
    }

    private static Optional<LineChart> of(List<Segment> segments, List<Segment> putIn, boolean owed, LocalDate markDay, long markCents,
            LongFunction<String> format, String second) {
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
        long captionLowest = lowest;
        long captionHighest = highest;
        if (!putIn.isEmpty()) {
            // Issues #705 and #707, one rule for every history chart: the caption names the figure the chart is about, the solid line; a dashed
            // line (reserved, put in) is context. The scale still covers both lines. Without a second line there is nothing to tell apart.
            long solidLowest = Long.MAX_VALUE;
            long solidHighest = Long.MIN_VALUE;
            for (Segment segment : segments) {
                for (Step step : segment.steps()) {
                    solidLowest = Math.min(solidLowest, step.cents());
                    solidHighest = Math.max(solidHighest, step.cents());
                }
            }
            if (solidLowest <= solidHighest) {
                captionLowest = solidLowest;
                captionHighest = solidHighest;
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
        Rows rows = points(segments, putIn, first, last, format);
        Mark mark = markDay == null ? null : new Mark((int) ChronoUnit.DAYS.between(first, markDay), y(markCents, highest, range),
                DateText.longDate(markDay), format.apply(markCents), markCents < 0);
        return Optional.of(new LineChart(paths(segments, first, highest, range), paths(putIn, first, highest, range), width, zero,
                DateText.longDate(first), DateText.longDate(last), format.apply(captionLowest), format.apply(captionHighest), owed,
                rows.points(), mark, rows.thinnedBefore(), second, format.apply(highest), format.apply(lowest)));
    }

    /** The last year keeps a row for every change; before it the table is cut to one row per month (issue #374). One day more than a year, so a leap year is whole. */
    static final int FULL_DAYS = 366;

    /** The rows of the table, and the day before which they were thinned (null when they were not). */
    private record Rows(List<Point> points, String thinnedBefore) {
    }

    /**
     * The rows of the Details table: no arithmetic on amounts, only which step stands on a day. A history longer than a year (up to about 730 rows
     * for two years of daily changes, issue #374) keeps every change of the last {@value #FULL_DAYS} days; before them it keeps one row per month, the
     * value that stood on the first day of the month (or of the history), and every break row, so a break never turns into a value. Only when that
     * makes the table shorter: a long flat line keeps its one row.
     */
    private static Rows points(List<Segment> segments, List<Segment> putIn, LocalDate first, LocalDate last, LongFunction<String> format) {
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
        TreeSet<LocalDate> shown = days;
        LocalDate cut = last.minusDays(FULL_DAYS);
        String thinnedBefore = null;
        if (first.isBefore(cut)) {
            TreeSet<LocalDate> thinned = new TreeSet<>(days.tailSet(cut));
            for (LocalDate day : days.headSet(cut)) {
                // a break row, and the day a value resumes after a break: otherwise the readout would still say "no current balance" on a day that has one
                if (standing(segments, day).isEmpty() || standing(segments, day.minusDays(1)).isEmpty()) {
                    thinned.add(day);
                }
            }
            for (YearMonth month = YearMonth.from(first); month.atDay(1).isBefore(cut); month = month.plusMonths(1)) {
                LocalDate day = month.atDay(1).isBefore(first) ? first : month.atDay(1);
                if (day.isBefore(cut)) {
                    thinned.add(day);
                }
            }
            if (thinned.size() < days.size()) {
                shown = thinned;
                thinnedBefore = DateText.longDate(cut);
            }
        }
        List<Point> points = new ArrayList<>();
        for (LocalDate day : shown) {
            points.add(new Point((int) ChronoUnit.DAYS.between(first, day), DateText.longDate(day),
                    standing(segments, day).map(cents -> format.apply(cents)).orElse(null),
                    standing(putIn, day).map(cents -> format.apply(cents)).orElse(null)));
        }
        return new Rows(points, thinnedBefore);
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
