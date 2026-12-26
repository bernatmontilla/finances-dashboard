package finances.settings;

import finances.money.Freshness;
import finances.money.SpendingSignals;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What the owner chose about what happens by itself (docs/decisions/more-settings.md): one row in {@code automation_settings}, written only here. What the
 * owner did not set follows the configuration of the installation. Nothing is cached, because a restore swaps the database file under a running application.
 */
@Service
public class AutomationSettings {

    private static final Logger LOG = LoggerFactory.getLogger(AutomationSettings.class);

    public static final int MAX_DAYS = 400;
    /** The daily update runs once a day, so a lower limit would mark a figure as out of date every day. */
    public static final int MIN_BANK_HOURS = 26;
    public static final int MAX_BANK_HOURS = 336;
    /** The most equal choices in a row the owner can ask for before a payee is filed without asking. */
    public static final int MAX_FILE_AFTER = 3;

    /** What is stored; null for what the owner did not set. */
    public record Stored(LocalTime syncTime, Ages ages, SpendingSignals.Sensitivity spendingWarning, int fileAfter, Instant changedAt) {
    }

    /** How old a figure may get before it is out of date; null for what follows the configuration. */
    public record Ages(Integer currentDays, Integer savingsDays, Integer investmentDays, Integer debtDays, Integer bankSyncHours) {

        public static final Ages NONE = new Ages(null, null, null, null, null);

        public Ages {
            if (outside(currentDays, 1, MAX_DAYS) || outside(savingsDays, 1, MAX_DAYS) || outside(investmentDays, 1, MAX_DAYS)
                    || outside(debtDays, 1, MAX_DAYS) || outside(bankSyncHours, MIN_BANK_HOURS, MAX_BANK_HOURS)) {
                throw new IllegalArgumentException("ages");
            }
        }

        private static boolean outside(Integer value, int least, int most) {
            return value != null && (value < least || value > most);
        }
    }

    /** The most copies an automatic backup can keep. */
    public static final int MAX_BACKUPS = 60;

    /** How often a backup is made by itself. */
    public enum BackupEvery {
        WEEK(7), DAY(1), OFF(0);

        private final int days;

        BackupEvery(int days) {
            this.days = days;
        }

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Optional<BackupEvery> of(String code) {
            return Arrays.stream(values()).filter(one -> one.code().equals(code)).findFirst();
        }
    }

    /** The plan for automatic backups: how often, how many are kept, and the folder (null for the one in the data folder). */
    public record BackupPlan(BackupEvery every, int keep, String folder) {

        public BackupPlan {
            if (keep < 1 || keep > MAX_BACKUPS) {
                throw new IllegalArgumentException("keep");
            }
        }

        public boolean on() {
            return every != BackupEvery.OFF;
        }

        public int days() {
            return every.days;
        }
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public AutomationSettings(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Stored stored() {
        return jdbc.sql("select sync_time, current_days, savings_days, investment_days, debt_days, bank_sync_hours, spending_warning, file_after, changed_at"
                        + " from automation_settings where id = 1")
                .query((rs, row) -> {
                    String time = rs.getString("sync_time");
                    String changed = rs.getString("changed_at");
                    return new Stored(time(time).orElse(null), // one that is no time of day follows the configuration
                            new Ages(number(rs, "current_days"), number(rs, "savings_days"),
                                    number(rs, "investment_days"), number(rs, "debt_days"), number(rs, "bank_sync_hours")),
                            SpendingSignals.Sensitivity.of(rs.getString("spending_warning")).orElse(SpendingSignals.Sensitivity.NORMAL), rs.getInt("file_after"),
                            changed == null ? null : Instant.parse(changed));
                })
                .optional()
                .orElseThrow(() -> new IllegalStateException("the automation settings row is missing"));
    }

    private static Integer number(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    /** The time of the daily update the owner set; empty when the configuration applies. */
    public Optional<LocalTime> syncTime() {
        return Optional.ofNullable(stored().syncTime());
    }

    /** The limits of {@code configured} with what the owner set in their place. The limits of the three sources are configuration only. */
    public Freshness.Limits limits(Freshness.Limits configured) {
        Ages ages = stored().ages();
        return new Freshness.Limits(or(ages.bankSyncHours(), configured.bankSyncHours()), or(ages.currentDays(), configured.currentDays()),
                or(ages.savingsDays(), configured.savingsDays()), or(ages.investmentDays(), configured.investmentDays()), or(ages.debtDays(), configured.debtDays()),
                configured.afterTaxHours(), configured.privateExpensesHours(), configured.businessFixedCostsHours());
    }

    private static int or(Integer set, int configured) {
        return set == null ? configured : set;
    }

    public SpendingSignals.Sensitivity spendingWarning() {
        return stored().spendingWarning();
    }

    /** After how many equal choices in a row a payment is filed without asking; 0 is never. */
    public int fileAfter() {
        return stored().fileAfter();
    }

    /** A time as a time field sends it, {@code HH:mm}; empty for anything else. */
    public static Optional<LocalTime> time(String typed) {
        try {
            return typed == null || !typed.matches("\\d{2}:\\d{2}") ? Optional.empty() : Optional.of(LocalTime.parse(typed));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** Null goes back to the configuration. */
    public void setSyncTime(LocalTime time) {
        set("sync_time", time == null ? null : time.toString());
        LOG.info("Time of the daily update changed");
    }

    public void setAges(Ages ages) {
        jdbc.sql("update automation_settings set current_days = ?, savings_days = ?, investment_days = ?, debt_days = ?, bank_sync_hours = ?, changed_at = ? where id = 1")
                .params(Arrays.asList(ages.currentDays(), ages.savingsDays(), ages.investmentDays(), ages.debtDays(), ages.bankSyncHours(),
                        Instant.now(clock).toString()))
                .update();
        LOG.info("Limits for out-of-date figures changed");
    }

    public void setSpendingWarning(SpendingSignals.Sensitivity sensitivity) {
        set("spending_warning", sensitivity.code());
    }

    public void setFileAfter(int choices) {
        if (choices < 0 || choices > MAX_FILE_AFTER) {
            throw new IllegalArgumentException("choices");
        }
        set("file_after", choices);
        LOG.info("Automatic filing changed");
    }

    public BackupPlan backup() {
        return jdbc.sql("select backup_every, backup_keep, backup_folder from automation_settings where id = 1")
                .query((rs, row) -> new BackupPlan(BackupEvery.of(rs.getString("backup_every")).orElse(BackupEvery.WEEK), rs.getInt("backup_keep"), rs.getString("backup_folder")))
                .single();
    }

    public void setBackup(BackupPlan plan) {
        jdbc.sql("update automation_settings set backup_every = ?, backup_keep = ?, backup_folder = ?, changed_at = ? where id = 1")
                .params(Arrays.asList(plan.every().code(), plan.keep(), plan.folder(), Instant.now(clock).toString()))
                .update();
        LOG.info("Automatic backup changed");
    }

    /** {@code column} is a name from this class, never what was typed. */
    private void set(String column, Object value) {
        jdbc.sql("update automation_settings set " + column + " = ?, changed_at = ? where id = 1")
                .params(Arrays.asList(value, Instant.now(clock).toString()))
                .update();
    }
}
