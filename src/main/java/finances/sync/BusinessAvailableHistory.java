package finances.sync;

import finances.accounts.AccountService;
import finances.money.BalanceSeries;
import finances.money.BuildUp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The history of Business available (issue #276): one row per day, kept from the day it was first recorded. The figure is the headline's
 * ({@link HeadlineService}) and is never calculated again here. {@link #record()} writes only the row of today and replaces it while the day
 * lasts, except that a stale reading never replaces a good one (the last good value stays, hard rule 9); a row of another day is never touched, and nothing is rebuilt for a past day, because what a reservation held then is not known.
 * A hidden figure (no source, no value yet, too large) stores nothing: unknown is not zero. Not exported (derived), but in a backup (the
 * database file). Nothing here logs and no GET calls {@link #record()}.
 */
@Service
public class BusinessAvailableHistory {

    private final JdbcClient jdbc;
    private final HeadlineService headlines;
    private final AccountService accounts;
    private final Clock clock;

    BusinessAvailableHistory(JdbcClient jdbc, HeadlineService headlines, AccountService accounts, Clock clock) {
        this.jdbc = jdbc;
        this.headlines = headlines;
        this.accounts = accounts;
        this.clock = clock;
    }

    /** One stored day: the figure, the reserved amount it used, and whether the headline marked it stale. */
    public record Day(LocalDate day, long availableCents, long reservedCents, boolean stale) {
    }

    /** Stores today's row from the headline; keeps an earlier row of today when the figure is hidden, or stale while the row is good. Returns whether a row was written. */
    public boolean record() {
        BuildUp.Result result = headlines.headlines().business().result();
        if (!result.shown()) {
            return false;
        }
        String today = accounts.today().toString();
        jdbc.sql("""
                insert into business_available_day (day, available_cents, reserved_cents, stale, recorded_at)
                values (:day, :available, :reserved, :stale, :at)
                on conflict (day) do update set available_cents = excluded.available_cents, reserved_cents = excluded.reserved_cents,
                    stale = excluded.stale, recorded_at = excluded.recorded_at
                where business_available_day.day = :today and (business_available_day.stale = 1 or excluded.stale = 0)""")
                .param("day", today).param("available", result.total().cents()).param("reserved", result.reserved().cents())
                .param("stale", result.isStale() ? 1 : 0).param("at", Instant.now(clock).toString()).param("today", today)
                .update();
        return true;
    }

    /** The stored days, oldest first. */
    public List<Day> days() {
        return jdbc.sql("select day, available_cents, reserved_cents, stale from business_available_day order by day")
                .query((rs, n) -> new Day(LocalDate.parse(rs.getString("day")), rs.getLong("available_cents"), rs.getLong("reserved_cents"),
                        rs.getInt("stale") == 1))
                .list();
    }

    /** The first day with a row, or null when nothing was recorded yet. */
    public LocalDate startedOn() {
        return jdbc.sql("select min(day) from business_available_day").query(LocalDate.class).optional().orElse(null);
    }

    /** The days that go into the line: a stale day is left out, so it is a break (hard rule 9). */
    public static List<BalanceSeries.DayValue> series(List<Day> days) {
        return days.stream().filter(d -> !d.stale()).map(d -> new BalanceSeries.DayValue(d.day(), d.availableCents())).toList();
    }
}
