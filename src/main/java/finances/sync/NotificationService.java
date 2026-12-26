package finances.sync;

import finances.money.Money;
import finances.outbound.NtfyAddress;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The notification channel (issue #318, docs/decisions/arch-notifications-ntfy.md): sends a message through {@link NtfyClient}, remembers what was
 * sent so the same event is never sent twice, and keeps the owner's switches. It sends nothing by itself; each later kind of notification calls
 * {@link #send}.
 *
 * <p>{@code send} never throws to its caller, so a sync or a page never breaks because the channel did. Sends are serialised with a lock; the
 * request is made with no database transaction open, and one short transaction then stores the sent event and the record of the attempt. A failed
 * send stores nothing in {@code notification_sent}, so the event is tried again the next time. Nothing is cached: a restore swaps the database
 * file under a running application. A failure logs only the kind and the status or the reason code (hard rule 11): never the address, the token,
 * a title or a text.
 */
@Service
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);

    /** The newest attempts kept. */
    static final int ATTEMPTS_KEPT = 20;

    /** What {@link #send} did. */
    public enum Outcome {
        SENT, ALREADY_SENT, SWITCHED_OFF, NOT_CONFIGURED, FAILED
    }

    /** How a test ended. */
    public enum TestResult {
        NOT_CONFIGURED, SENT, FAILED, BUSY
    }

    /** One message that was sent: the kind (a code) and when. Never its content. */
    public record Sent(String kind, Instant sentAt) {}

    /** One try: when, which kind, how it ended ({@code reason} is a code, {@code status} the HTTP status of an answer that was not 2xx). */
    public record Attempt(Instant at, String kind, boolean ok, String reason, Integer status) {}

    /** The newest attempt (null when there was none) and the moment of the newest message that was sent (null when none was). */
    public record Status(Attempt newest, Instant newestOkAt) {}

    /**
     * The owner's switch "include amounts and names" and the free-to-spend threshold as stored, with the moment of the last save (null until
     * the first).
     */
    public record StoredSettings(boolean includeAmountsAndNames, long freeToSpendBelowCents, Instant changedAt) {}

    /** When the weekly digest is due (issue #322): the ISO day of the week (1 = Monday ... 7 = Sunday) and the time of day. */
    public record DigestSchedule(int day, LocalTime time) {}

    /** The digest's default: Sunday evening. */
    static final DigestSchedule DEFAULT_DIGEST = new DigestSchedule(7, LocalTime.of(19, 0));

    private static final Pattern DIGEST_TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

    /** Whether a text is a time of day as {@code HH:mm}. */
    public static boolean validDigestTime(String time) {
        return time != null && DIGEST_TIME.matcher(time).matches();
    }

    /** The most the free-to-spend threshold can be, in cents (one million euros). */
    public static final long MAX_THRESHOLD_CENTS = 100_000_000L;

    /** One stored switch of a kind. */
    public record StoredSwitch(String kind, boolean enabled, Instant changedAt) {}

    /**
     * Two letters, two check digits, then 11 to 30 letters or digits, compact or in groups of four (the last group 1 to 4) with single spaces. Run
     * on upper-cased text, without word boundaries: an IBAN glued to other text is still found.
     */
    private static final Pattern IBAN_SHAPE = Pattern.compile("[A-Z]{2}[0-9]{2}([A-Z0-9]{11,30}|(?: [A-Z0-9]{4}){2,7}(?: [A-Z0-9]{1,4})?)");
    private static final int IBAN_MIN_DIGITS = 7;

    private static final List<String> PRIVATE_SUFFIXES = List.of(".local", ".lan", ".internal", ".home.arpa", ".ts.net");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern IPV6_LOOPBACK = Pattern.compile("::1|(0{1,4}:){7}0{0,3}1|(0{1,4}:){1,6}:0{0,3}1");

    private final JdbcClient jdbc;
    private final NtfyClient client;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final Predicate<NotificationKind> switchable;
    private final Predicate<NotificationKind> oncePerEvent;
    private final ReentrantLock lock = new ReentrantLock();

    @Autowired
    public NotificationService(JdbcClient jdbc, NtfyClient client, Clock clock, PlatformTransactionManager transactionManager) {
        this(jdbc, client, clock, transactionManager, NotificationKind::switchable, NotificationKind::oncePerEvent);
    }

    /**
     * With the two rules given: the kinds the owner can switch and the kinds sent once per event. The application passes the flags of
     * {@link NotificationKind}; a test passes others, to exercise the machinery before a real kind has these flags.
     */
    NotificationService(JdbcClient jdbc, NtfyClient client, Clock clock, PlatformTransactionManager transactionManager,
            Predicate<NotificationKind> switchable, Predicate<NotificationKind> oncePerEvent) {
        this.jdbc = jdbc;
        this.client = client;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
        this.switchable = switchable;
        this.oncePerEvent = oncePerEvent;
    }

    // ----- sending

    /**
     * Sends the message of an event once. {@code subject} is what the event is about, ids and periods only (for example
     * {@code budget:12:2026-11}), never a name or an amount. Waits for a send that is running.
     */
    public Outcome send(NotificationKind kind, String subject, NotificationMessage message) {
        lock.lock();
        try {
            return attempt(kind, subject, message);
        } finally {
            lock.unlock();
        }
    }

    /** Sends the test message and waits for the answer (the exchange has a hard cap); the test is not once per event. */
    public TestResult sendTest() {
        if (!client.configured()) {
            return TestResult.NOT_CONFIGURED;
        }
        if (!lock.tryLock()) {
            return TestResult.BUSY;
        }
        try {
            return switch (attempt(NotificationKind.TEST, Instant.now(clock).toString(), NotificationMessages.test())) {
                case SENT -> TestResult.SENT;
                case NOT_CONFIGURED -> TestResult.NOT_CONFIGURED;
                default -> TestResult.FAILED;
            };
        } finally {
            lock.unlock();
        }
    }

    /** With the lock held. Catches everything. */
    private Outcome attempt(NotificationKind kind, String subject, NotificationMessage message) {
        try {
            if (!client.configured()) {
                return Outcome.NOT_CONFIGURED;
            }
            if (message.kind() != kind) {
                return Outcome.FAILED;
            }
            if (!enabled(kind)) {
                return Outcome.SWITCHED_OFF;
            }
            if (oncePerEvent.test(kind) && alreadySent(kind, subject)) {
                return Outcome.ALREADY_SENT;
            }
            Instant at = Instant.now(clock);
            if (looksLikeIban(message.title()) || looksLikeIban(message.text()) || looksLikeIban(message.pagePath())) {
                // Hard rule 7: an IBAN never leaves, in any mode. Recorded as failed so the owner sees why; nothing is stored as sent.
                record(kind, subject, at, "iban", null);
                LOG.warn("A notification ({}) was not sent: iban.", kind.code());
                return Outcome.FAILED;
            }
            String reason = null;
            Integer status = null;
            try {
                client.send(message.title(), message.text(), message.priority(), message.pagePath());
            } catch (NtfyException e) {
                reason = e.reason().code();
                status = e.reason() == NtfyException.Reason.STATUS ? e.status() : null;
            } catch (RuntimeException e) {
                reason = "unexpected";
            }
            record(kind, subject, at, reason, status);
            if (reason == null) {
                LOG.info("A notification ({}) was sent.", kind.code());
                return Outcome.SENT;
            }
            LOG.warn("A notification ({}) was not sent: {}{}.", kind.code(), reason, status == null ? "" : " " + status);
            return Outcome.FAILED;
        } catch (RuntimeException e) {
            LOG.warn("A notification ({}) could not be handled ({}).", kind.code(), e.getClass().getSimpleName());
            return Outcome.FAILED;
        }
    }

    /**
     * Whether the text holds something shaped like an IBAN (shape only, no checksum: a mistyped IBAN is still an IBAN, and the fictional ones fail
     * the checksum). The part after the check digits must hold at least seven digits, so words like {@code AB12 OVER THEN THAT} pass.
     */
    static boolean looksLikeIban(String text) {
        if (text == null) {
            return false;
        }
        String upper = text.toUpperCase(Locale.ROOT); // may be longer than text (ß becomes SS), so never bound the loop by text.length()
        var matcher = IBAN_SHAPE.matcher(upper);
        int from = 0;
        while (matcher.find(from)) {
            long digits = matcher.group().substring(4).chars().filter(c -> c >= '0' && c <= '9').count();
            if (digits >= IBAN_MIN_DIGITS) {
                return true;
            }
            from = matcher.start() + 1;
        }
        return false;
    }

    private boolean alreadySent(NotificationKind kind, String subject) {
        return jdbc.sql("select count(*) from notification_sent where kind = :kind and subject = :subject")
                .param("kind", kind.code()).param("subject", subject).query(Long.class).single() > 0;
    }

    /** The highest number that was sent after {@code prefix} in the subjects of a kind, or 0 when none was. */
    long highestSent(NotificationKind kind, String prefix) {
        return jdbc.sql("select coalesce(max(cast(substr(subject, :from) as integer)), 0) from notification_sent where kind = :kind and substr(subject, 1, :from - 1) = :prefix")
                .param("from", prefix.length() + 1).param("kind", kind.code()).param("prefix", prefix).query(Long.class).single();
    }

    /** One short transaction: the sent event (only for a send that went well) and the record of the attempt, which keeps the newest 20. */
    private void record(NotificationKind kind, String subject, Instant at, String reason, Integer status) {
        inTransaction.executeWithoutResult(tx -> {
            if (reason == null) {
                jdbc.sql("insert or ignore into notification_sent (kind, subject, sent_at) values (:kind, :subject, :at)")
                        .param("kind", kind.code()).param("subject", subject).param("at", at.toString()).update();
            }
            jdbc.sql("insert into notification_attempts (at, kind, outcome, reason, status) values (:at, :kind, :outcome, :reason, :status)")
                    .param("at", at.toString()).param("kind", kind.code()).param("outcome", reason == null ? "ok" : "failed")
                    .param("reason", reason).param("status", status).update();
            jdbc.sql("delete from notification_attempts where id not in (select id from notification_attempts order by id desc limit :kept)")
                    .param("kept", ATTEMPTS_KEPT).update();
        });
    }

    // ----- what the pages show

    /** The address the owner can set in Settings (docs/decisions/phone-setup.md). */
    public NtfyAddress address() {
        return client.address();
    }

    /** What became of a change of the address. */
    public enum AddressChange { REFUSED, DONE, AMOUNTS_OFF }

    /**
     * Changes where messages go. The owner allowed amounts and names for the server of that moment, so with another server that is not on a private network
     * they are off again ({@link AddressChange#AMOUNTS_OFF}); they are off during the change too, so no message leaves with them in between.
     */
    public AddressChange changeAddress(Predicate<NtfyAddress> change) {
        boolean included = includeAmountsAndNames();
        String before = client.host();
        if (included) {
            include(false);
        }
        boolean changed = false;
        try {
            changed = change.test(client.address());
        } finally {
            String now = client.host();
            if (included && (now == null || now.equalsIgnoreCase(before) || privateHost(now))) {
                include(true);
            }
        }
        return !changed ? AddressChange.REFUSED : included && !includeAmountsAndNames() ? AddressChange.AMOUNTS_OFF : AddressChange.DONE;
    }

    private void include(boolean on) {
        jdbc.sql("update notification_settings set include_amounts_and_names = :on, changed_at = :at where id = 1").param("on", on ? 1 : 0)
                .param("at", Instant.now(clock).toString()).update();
    }

    /** Whether the installer configured an address: what is left when the owner removes theirs. */
    public boolean installed() {
        return client.installed();
    }

    /** The address of the dashboard for a link in a message: the one the installer configured, or null. */
    public String configuredLink() {
        return client.configuredLink();
    }

    /** Whether messages have somewhere to go: the address the owner set, or {@code finances.outbound.ntfy.url}. */
    public boolean configured() {
        return client.configured();
    }

    public boolean https() {
        return client.https();
    }

    public boolean tokenPresent() {
        return client.tokenPresent();
    }

    /** A token that travels over plain http to a host that is not this machine: shown as a warning, never refused. */
    public boolean tokenOverPlainHttp() {
        return client.configured() && !client.https() && client.tokenPresent() && !loopback(client.host());
    }

    /** Amounts and names may leave, and the ntfy host is not on a private network (see {@link #privateHost}): shown as a warning, never refused. */
    public boolean hostWarning() {
        return client.configured() && includeAmountsAndNames() && !privateHost(client.host());
    }

    /** The newest messages that were sent, newest first. */
    public List<Sent> lastSent(int limit) {
        return jdbc.sql("select kind, sent_at from notification_sent order by id desc limit :limit").param("limit", limit)
                .query((rs, row) -> new Sent(rs.getString("kind"), Instant.parse(rs.getString("sent_at")))).list();
    }

    /** The newest attempt and the moment of the newest message that was sent. */
    public Status status() {
        Attempt newest = jdbc.sql("select at, kind, outcome, reason, status from notification_attempts order by id desc limit 1")
                .query((rs, row) -> {
                    int status = rs.getInt("status");
                    Integer shown = rs.wasNull() ? null : status;
                    return new Attempt(Instant.parse(rs.getString("at")), rs.getString("kind"), "ok".equals(rs.getString("outcome")),
                            rs.getString("reason"), shown);
                }).optional().orElse(null);
        Instant newestOk = null;
        for (String sql : List.of("select sent_at from notification_sent order by id desc limit 1",
                "select at from notification_attempts where outcome = 'ok' order by id desc limit 1")) {
            Instant moment = jdbc.sql(sql).query(String.class).optional().map(Instant::parse).orElse(null);
            if (moment != null && (newestOk == null || moment.isAfter(newestOk))) {
                newestOk = moment;
            }
        }
        return new Status(newest, newestOk);
    }

    /**
     * The newest attempt when a channel is configured and that attempt failed (issue #414), empty otherwise: the one rule for the overview and
     * for Settings. Only the newest attempt counts, never the age of the last message, because weeks without an event are normal. Reads only.
     */
    public Optional<Attempt> failure() {
        if (!configured()) {
            return Optional.empty();
        }
        Attempt newest = status().newest();
        return newest == null || newest.ok() ? Optional.empty() : Optional.of(newest);
    }

    // ----- the owner's switches

    /** Whether a message may carry amounts and names (the owner's switch; off until it is turned on). */
    public boolean includeAmountsAndNames() {
        return jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).optional().orElse(0) == 1;
    }

    /** Whether a kind is on: a kind the owner cannot switch always is, and a kind with no stored switch is. */
    public boolean enabled(NotificationKind kind) {
        if (!switchable.test(kind)) {
            return true;
        }
        return jdbc.sql("select enabled from notification_switches where kind = :kind").param("kind", kind.code())
                .query(Integer.class).optional().orElse(1) == 1;
    }

    /**
     * Stores the include switch and the on/off state of each given kind, in one transaction. A kind the owner cannot switch is refused
     * ({@link IllegalArgumentException}) and nothing is stored. A kind whose state does not change keeps its row and its moment.
     */
    public void save(boolean includeAmountsAndNames, Map<NotificationKind, Boolean> switches) {
        save(includeAmountsAndNames, null, switches);
    }

    /**
     * The same, and the threshold below which Private free to spend is announced ({@code null} keeps the stored one). A threshold below zero or
     * above {@value #MAX_THRESHOLD_CENTS} cents is refused ({@link IllegalArgumentException}) and nothing is stored.
     */
    public void save(boolean includeAmountsAndNames, Long freeToSpendBelowCents, Map<NotificationKind, Boolean> switches) {
        save(includeAmountsAndNames, freeToSpendBelowCents, null, null, switches);
    }

    /**
     * The same, and the day ({@code 1} to {@code 7}) and time ({@code HH:mm}) of the weekly digest (issue #322); {@code null} keeps the stored
     * one. A day or a time that is not valid is refused ({@link IllegalArgumentException}) and nothing is stored.
     */
    public void save(boolean includeAmountsAndNames, Long freeToSpendBelowCents, Integer digestDay, String digestTime,
            Map<NotificationKind, Boolean> switches) {
        save(includeAmountsAndNames, freeToSpendBelowCents, null, digestDay, digestTime, switches);
    }

    /**
     * The same, and the threshold below which Business available is announced (issue #439); {@code null} keeps the stored one. Refused like the
     * free-to-spend threshold when below zero or above {@value #MAX_THRESHOLD_CENTS} cents.
     */
    public void save(boolean includeAmountsAndNames, Long freeToSpendBelowCents, Long businessAvailableBelowCents, Integer digestDay, String digestTime,
            Map<NotificationKind, Boolean> switches) {
        if (freeToSpendBelowCents != null && (freeToSpendBelowCents < 0 || freeToSpendBelowCents > MAX_THRESHOLD_CENTS)) {
            throw new IllegalArgumentException("The threshold is from zero to one million euros.");
        }
        if (businessAvailableBelowCents != null && (businessAvailableBelowCents < 0 || businessAvailableBelowCents > MAX_THRESHOLD_CENTS)) {
            throw new IllegalArgumentException("The threshold is from zero to one million euros.");
        }
        if (digestDay != null && (digestDay < 1 || digestDay > 7)) {
            throw new IllegalArgumentException("The digest day is from 1 to 7.");
        }
        if (digestTime != null && !validDigestTime(digestTime)) {
            throw new IllegalArgumentException("The digest time is a time of day like 19:00.");
        }
        for (NotificationKind kind : switches.keySet()) {
            if (!switchable.test(kind)) {
                throw new IllegalArgumentException("That kind of notification cannot be switched.");
            }
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(tx -> {
            jdbc.sql("insert into notification_settings (id, include_amounts_and_names, changed_at) values (1, :include, :at) "
                    + "on conflict (id) do update set include_amounts_and_names = excluded.include_amounts_and_names, changed_at = excluded.changed_at")
                    .param("include", includeAmountsAndNames ? 1 : 0).param("at", now).update();
            if (freeToSpendBelowCents != null) {
                jdbc.sql("update notification_settings set free_to_spend_below_cents = :below where id = 1").param("below", freeToSpendBelowCents).update();
            }
            if (businessAvailableBelowCents != null) {
                jdbc.sql("update notification_settings set business_available_below_cents = :below where id = 1").param("below", businessAvailableBelowCents)
                        .update();
            }
            if (digestDay != null) {
                jdbc.sql("update notification_settings set digest_day = :day where id = 1").param("day", digestDay).update();
            }
            if (digestTime != null) {
                jdbc.sql("update notification_settings set digest_time = :time where id = 1").param("time", digestTime).update();
            }
            switches.forEach((kind, on) -> {
                if (enabled(kind) != on) {
                    jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values (:kind, :enabled, :at) "
                            + "on conflict (kind) do update set enabled = excluded.enabled, changed_at = excluded.changed_at")
                            .param("kind", kind.code()).param("enabled", on ? 1 : 0).param("at", now).update();
                }
            });
        });
    }

    /** The stored switch "include amounts and names", the threshold and when they were last saved (for the export). */
    public StoredSettings storedSettings() {
        return jdbc.sql("select include_amounts_and_names, free_to_spend_below_cents, changed_at from notification_settings where id = 1")
                .query((rs, row) -> new StoredSettings(rs.getInt("include_amounts_and_names") == 1, rs.getLong("free_to_spend_below_cents"),
                        rs.getString("changed_at") == null ? null : Instant.parse(rs.getString("changed_at"))))
                .optional().orElse(new StoredSettings(false, 0, null));
    }

    /** When the weekly digest is due (issue #322), read each time: a restore swaps the database file under a running application. */
    public DigestSchedule digestSchedule() {
        return jdbc.sql("select digest_day, digest_time from notification_settings where id = 1")
                .query((rs, row) -> new DigestSchedule(rs.getInt("digest_day"), LocalTime.parse(rs.getString("digest_time"))))
                .optional().orElse(DEFAULT_DIGEST);
    }

    /** The threshold below which Private free to spend is announced; zero means only below zero. */
    public Money freeToSpendBelow() {
        return Money.ofCents(jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).optional().orElse(0L));
    }

    /**
     * The forecast warning threshold the owner set in Settings (issue #210), empty when none was set and the configuration applies. It is read
     * by {@code ForecastService}; this is the one place that writes it.
     */
    public Optional<Money> forecastWarnBelow() {
        return jdbc.sql("select forecast_warn_below_cents from notification_settings where id = 1").query((rs, row) -> {
            long cents = rs.getLong(1);
            return rs.wasNull() ? Optional.<Money>empty() : Optional.of(Money.ofCents(cents));
        }).optional().orElse(Optional.empty());
    }

    /**
     * Stores the forecast warning threshold, or {@code null} to go back to the configuration (issue #210). Refused like the other thresholds when
     * below zero or above {@value #MAX_THRESHOLD_CENTS} cents; nothing is stored then.
     */
    public void saveForecastWarnBelow(Long cents) {
        if (cents != null && (cents < 0 || cents > MAX_THRESHOLD_CENTS)) {
            throw new IllegalArgumentException("The threshold is from zero to one million euros.");
        }
        jdbc.sql("update notification_settings set forecast_warn_below_cents = :below where id = 1").param("below", cents).update();
    }

    /** The threshold below which Business available is announced (issue #439); zero means only below zero. */
    public Money businessAvailableBelow() {
        return Money.ofCents(jdbc.sql("select business_available_below_cents from notification_settings where id = 1").query(Long.class).optional().orElse(0L));
    }

    // ----- episodes (issue #320)

    /**
     * Starts the episode of a kind when none is open and returns when the open one started: a figure that stays below its line is one episode,
     * so one event. The moment is the subject's, never shown.
     */
    public Instant openEpisode(NotificationKind kind) {
        String now = Instant.now(clock).toString();
        return inTransaction.execute(tx -> {
            jdbc.sql("insert or ignore into notification_episodes (kind, started_at) values (:kind, :at)").param("kind", kind.code()).param("at", now).update();
            return Instant.parse(jdbc.sql("select started_at from notification_episodes where kind = :kind").param("kind", kind.code())
                    .query(String.class).single());
        });
    }

    /** Ends the episode of a kind (the figure is back above its line); a later drop is a new episode. */
    public void closeEpisode(NotificationKind kind) {
        jdbc.sql("delete from notification_episodes where kind = :kind").param("kind", kind.code()).update();
    }

    // ----- goal episodes (issue #321)

    /**
     * Starts the episode of a savings goal when none is open and returns when the open one started: a goal that stays under water is one
     * episode, so one event. The moment is the subject's, never shown.
     */
    public Instant openGoalEpisode(long goalId) {
        String now = Instant.now(clock).toString();
        return inTransaction.execute(tx -> {
            jdbc.sql("insert or ignore into notification_goal_episodes (goal_id, started_at) values (:goal, :at)").param("goal", goalId).param("at", now).update();
            return Instant.parse(jdbc.sql("select started_at from notification_goal_episodes where goal_id = :goal").param("goal", goalId)
                    .query(String.class).single());
        });
    }

    /** Ends the episode of a goal (it is back above); a later drop is a new episode. */
    public void closeGoalEpisode(long goalId) {
        jdbc.sql("delete from notification_goal_episodes where goal_id = :goal").param("goal", goalId).update();
    }

    /** Ends every goal episode whose goal is not in {@code keep} (a goal that was reached or removed). */
    public void closeGoalEpisodesExcept(java.util.Set<Long> keep) {
        inTransaction.executeWithoutResult(tx -> {
            for (Long goalId : jdbc.sql("select goal_id from notification_goal_episodes").query(Long.class).list()) {
                if (!keep.contains(goalId)) {
                    closeGoalEpisode(goalId);
                }
            }
        });
    }

    /** Every stored switch, by kind (for the export). */
    public List<StoredSwitch> storedSwitches() {
        return jdbc.sql("select kind, enabled, changed_at from notification_switches order by kind")
                .query((rs, row) -> new StoredSwitch(rs.getString("kind"), rs.getInt("enabled") == 1, Instant.parse(rs.getString("changed_at"))))
                .list();
    }

    // ----- is the host private

    /**
     * Whether a host is on a private network, decided by its name alone (no DNS lookup); anything else is not, which errs toward the warning.
     * Private: this machine ({@code localhost}, a loopback address), an IPv4 address in 10/8, 172.16/12, 192.168/16 or 100.64/10, an IPv6
     * address in fc00::/7, a name of one label, and a name ending in {@code .local}, {@code .lan}, {@code .internal}, {@code .home.arpa} or
     * {@code .ts.net}.
     */
    public static boolean privateHost(String host) {
        String name = normalised(host);
        if (name == null) {
            return false;
        }
        if (name.contains(":")) {
            return IPV6_LOOPBACK.matcher(name).matches() || name.matches("f[cd][0-9a-f]{2}:.*");
        }
        int[] octets = ipv4(name);
        if (octets != null) {
            int a = octets[0];
            int b = octets[1];
            return a == 127 || a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 100 && b >= 64 && b <= 127);
        }
        if (name.equals("localhost") || name.endsWith(".localhost") || !name.contains(".")) {
            return true;
        }
        return PRIVATE_SUFFIXES.stream().anyMatch(name::endsWith);
    }

    /** Whether a host is this machine: {@code localhost} or a loopback address. */
    static boolean loopback(String host) {
        String name = normalised(host);
        if (name == null) {
            return false;
        }
        if (name.contains(":")) {
            return IPV6_LOOPBACK.matcher(name).matches();
        }
        int[] octets = ipv4(name);
        return octets != null ? octets[0] == 127 : name.equals("localhost") || name.endsWith(".localhost");
    }

    private static String normalised(String host) {
        if (host == null) {
            return null;
        }
        String name = host.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        if (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        return name.isEmpty() ? null : name;
    }

    /** The four numbers of an IPv4 address, or null when the text is not one. */
    private static int[] ipv4(String name) {
        java.util.regex.Matcher match = IPV4.matcher(name);
        if (!match.matches()) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            octets[i] = Integer.parseInt(match.group(i + 1));
            if (octets[i] > 255) {
                return null;
            }
        }
        return octets;
    }
}
