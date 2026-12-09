package finances.sync;

import finances.accounts.AccountService;
import finances.money.BalanceSeries;
import finances.money.BuildUp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The history of one headline number (issues #276 and #601): one row per day, kept from the day it was first recorded. The figure is the
 * headline's ({@link #figure()}, from {@link HeadlineService}) and is never calculated again here. {@link #record()} writes only the row of
 * today and replaces it while the day lasts, except that a stale reading never replaces a good one (the last good value stays, hard rule 9); a
 * row of another day is never touched, and nothing is rebuilt for a past day, because what a reservation held then is not known. A hidden
 * figure (no source, no value yet, too large) stores nothing: unknown is not zero. Not exported (derived), but in a backup (the database
 * file). Nothing here logs and no GET calls {@link #record()}. The table and the figure's column are names of this code, never input.
 */
public abstract class DailyHistory {

    private final JdbcClient jdbc;
    private final AccountService accounts;
    private final Clock clock;
    private final String table;
    private final String figureColumn;

    DailyHistory(JdbcClient jdbc, AccountService accounts, Clock clock, String table, String figureColumn) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.clock = clock;
        this.table = table;
        this.figureColumn = figureColumn;
    }

    /** One stored day: the figure, the reserved amount it used, and whether the headline marked it stale. */
    public record Day(LocalDate day, long availableCents, long reservedCents, boolean stale) {
    }

    /** The headline number this history keeps, as {@link HeadlineService} works it out now. */
    abstract BuildUp.Result figure();

    /** Stores today's row from the headline; keeps an earlier row of today when the figure is hidden, or stale while the row is good. Returns whether a row was written. */
    public boolean record() {
        BuildUp.Result result = figure();
        if (!result.shown()) {
            return false;
        }
        String today = accounts.today().toString();
        jdbc.sql("insert into " + table + " (day, " + figureColumn + ", reserved_cents, stale, recorded_at) values (:day, :available, :reserved, :stale, :at)"
                + " on conflict (day) do update set " + figureColumn + " = excluded." + figureColumn
                + ", reserved_cents = excluded.reserved_cents, stale = excluded.stale, recorded_at = excluded.recorded_at"
                + " where " + table + ".day = :today and (" + table + ".stale = 1 or excluded.stale = 0)")
                .param("day", today).param("available", result.total().cents()).param("reserved", result.reserved().cents())
                .param("stale", result.isStale() ? 1 : 0).param("at", Instant.now(clock).toString()).param("today", today)
                .update();
        return true;
    }

    /** The stored days, oldest first. */
    public List<Day> days() {
        return jdbc.sql("select day, " + figureColumn + " as figure, reserved_cents, stale from " + table + " order by day")
                .query((rs, n) -> new Day(LocalDate.parse(rs.getString("day")), rs.getLong("figure"), rs.getLong("reserved_cents"),
                        rs.getInt("stale") == 1))
                .list();
    }

    /** The first day with a row, or null when nothing was recorded yet. */
    public LocalDate startedOn() {
        return jdbc.sql("select min(day) from " + table).query(LocalDate.class).optional().orElse(null);
    }

    /** The reserved amounts of the same days, for the second line (issue #598): a stale day is left out here too, so both lines break together. */
    public static List<BalanceSeries.DayValue> reservedSeries(List<Day> days) {
        return days.stream().filter(d -> !d.stale()).map(d -> new BalanceSeries.DayValue(d.day(), d.reservedCents())).toList();
    }

    /** The days that go into the line: a stale day is left out, so it is a break (hard rule 9). */
    public static List<BalanceSeries.DayValue> series(List<Day> days) {
        return days.stream().filter(d -> !d.stale()).map(d -> new BalanceSeries.DayValue(d.day(), d.availableCents())).toList();
    }
}
