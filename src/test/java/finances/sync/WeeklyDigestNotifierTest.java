package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.data.DataFolder;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * The weekly to-do digest (issue #322): when it is due, that a week is sent once, that nothing is sent when nothing waits, and that a missed week is
 * made up once. On a real migrated SQLite file and a fake ntfy on this machine; the counts are handed in, so every case is exact. 2026-11-29 is a
 * Sunday. Fictional data only.
 */
class WeeklyDigestNotifierTest {

    private static final Instant SUNDAY_EVENING = Instant.parse("2026-11-29T19:00:00Z");

    @TempDir
    Path folder;

    DataFolder dataFolder;
    JdbcClient jdbc;
    FakeNtfy ntfy;
    BankHarness.MovableClock clock = new BankHarness.MovableClock(SUNDAY_EVENING);
    NotificationService notifications;
    WeeklyDigestNotifier notifier;
    WeeklyDigestNotifier.Counts counts = new WeeklyDigestNotifier.Counts(3, 1, 2);
    boolean countsFail;
    DataSourceTransactionManager manager;

    @BeforeEach
    void open() throws IOException {
        dataFolder = DataFolder.open(folder.toString());
        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(5000);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dataFolder.databaseFile());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        ntfy = new FakeNtfy();
        build(ntfy.url());
    }

    private void build(String url) {
        NtfyClient client = new NtfyClient(new NtfyToken(dataFolder), url, ntfy.base() + "/", Duration.ofSeconds(5));
        notifications = new NotificationService(jdbc, client, clock, manager);
        notifier = new WeeklyDigestNotifier(notifications, () -> {
            if (countsFail) {
                throw new IllegalStateException("Going out Corner Grocery 1,234.56 NL51XMPL0000000001");
            }
            return counts;
        }, clock);
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private void at(String instant) {
        clock.set(Instant.parse(instant));
    }

    private long sentRows() {
        return jdbc.sql("select count(*) from notification_sent").query(Long.class).single();
    }

    private static String title(FakeNtfy.Request request) {
        String header = request.header("Title");
        return new String(Base64.getDecoder().decode(header.substring("=?UTF-8?B?".length(), header.length() - 2)), StandardCharsets.UTF_8);
    }

    // ----- what is sent

    @Test
    void atTheDueMomentOneMessageWithTheThreeCountsAndALinkToTheInboxIsSent() {
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(title(request)).isEqualTo("Weekly to-do");
        assertThat(request.body()).isEqualTo("3 transactions to sort, 1 transfer proposal, 2 fixed-cost proposals waiting.");
        assertThat(request.header("Priority")).isEqualTo("3");
        assertThat(request.header("Click")).isEqualTo(ntfy.base() + "/review");
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("weekly_digest weekly_digest:2026-W48");
    }

    @Test
    void theTextIsTheSameWhetherOrNotAmountsAndNamesMayBeSentAndHoldsOnlyCounts() {
        notifications.save(true, Map.of());

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).isEqualTo("3 transactions to sort, 1 transfer proposal, 2 fixed-cost proposals waiting.");
    }

    @Test
    void singularAndPluralAreRightForEveryCount() {
        counts = new WeeklyDigestNotifier.Counts(1, 0, 1);

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).isEqualTo("1 transaction to sort, 1 fixed-cost proposal waiting.");
    }

    @Test
    void aPartWithACountOfZeroIsLeftOutOfTheSentenceWhateverTheCombination() {
        long[][] cases = {{3, 1, 2}, {3, 0, 2}, {3, 1, 0}, {0, 1, 2}, {3, 0, 0}, {0, 1, 0}, {0, 0, 2}, {1, 1, 1}, {0, 0, 0}};
        String[] expected = {"3 transactions to sort, 1 transfer proposal, 2 fixed-cost proposals waiting.", "3 transactions to sort, 2 fixed-cost proposals waiting.",
                "3 transactions to sort, 1 transfer proposal waiting.", "1 transfer proposal, 2 fixed-cost proposals waiting.", "3 transactions to sort.",
                "1 transfer proposal waiting.", "2 fixed-cost proposals waiting.", "1 transaction to sort, 1 transfer proposal, 1 fixed-cost proposal waiting.",
                "Nothing is waiting."};
        for (int i = 0; i < cases.length; i++) {
            assertThat(NotificationMessages.weeklyDigest(cases[i][0], cases[i][1], cases[i][2]).text()).as(java.util.Arrays.toString(cases[i])).isEqualTo(expected[i]);
        }
    }

    // ----- a failed digest is tried again within the week (issue #464)

    @Test
    void checkSaysWhetherATryAgainIsWorthItOnlyForAFailedSendOrAFailedCheck() {
        ntfy.answer(500);
        assertThat(notifier.check()).as("the server refused").isTrue();
        ntfy.answer(200);
        assertThat(notifier.check()).as("sent now").isFalse();
        assertThat(notifier.check()).as("already sent this week").isFalse();
        assertThat(ntfy.requests()).hasSize(2);

        at("2026-12-06T19:00:00Z");
        counts = new WeeklyDigestNotifier.Counts(0, 0, 0);
        assertThat(notifier.check()).as("nothing waits").isFalse();
        counts = new WeeklyDigestNotifier.Counts(1, 0, 0);
        notifications.save(false, Map.of(NotificationKind.WEEKLY_DIGEST, false));
        assertThat(notifier.check()).as("switched off").isFalse();
        notifications.save(false, Map.of(NotificationKind.WEEKLY_DIGEST, true));
        countsFail = true;
        assertThat(notifier.check()).as("the check itself failed").isTrue();
        countsFail = false;
        build("");
        assertThat(notifier.check()).as("no channel").isFalse();
    }

    @Test
    void aFailedDigestIsSentByALaterCheckOfTheSameWeekOnceUnderTheSameSubject() {
        ntfy.answer(500);
        assertThat(notifier.check()).isTrue();
        assertThat(sentRows()).isZero();
        ntfy.answer(200);
        at("2026-11-29T20:00:00Z");

        assertThat(notifier.check()).isFalse();
        at("2026-11-29T21:00:00Z");
        assertThat(notifier.check()).isFalse();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("weekly_digest:2026-W48");
    }

    // ----- once a week

    @Test
    void aSecondCheckLaterTheSameWeekSendsNothingAndTheNextWeekSendsAgain() {
        notifier.check();
        for (String later : new String[] {"2026-11-29T19:30:00Z", "2026-11-30T08:00:00Z", "2026-12-02T12:00:00Z", "2026-12-06T18:59:00Z"}) {
            at(later);
            notifier.check();
        }
        assertThat(ntfy.requests()).hasSize(1);

        at("2026-12-06T19:00:00Z");
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("weekly_digest:2026-W48", "weekly_digest:2026-W49");
    }

    @Test
    void justBeforeTheDueTimeTheCheckIsForThePreviousWeeksDueMomentSoNothingNewIsSentWhenThatWasSent() {
        at("2026-11-22T19:00:00Z");
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);

        at("2026-11-29T18:59:00Z");
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("weekly_digest:2026-W47");
    }

    @Test
    void aWeekThatWasMissedIsMadeUpOnceByTheCheckAtStartUp() {
        at("2026-11-22T19:00:00Z");
        notifier.check(); // the last week that went out; then the application is down from Saturday until Tuesday
        at("2026-12-01T09:00:00Z");

        notifier.check();
        at("2026-12-02T09:00:00Z");
        notifier.check();

        assertThat(ntfy.requests()).as("one for the missed week, none for the second start-up").hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("weekly_digest:2026-W47", "weekly_digest:2026-W48");
    }

    @Test
    void severalMissedWeeksGiveExactlyOneMessageForTheLatestWeek() {
        at("2026-11-08T19:00:00Z");
        notifier.check();
        at("2026-11-30T09:00:00Z"); // 22 days later: three Sundays have passed

        notifier.check();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id desc limit 1").query(String.class).single())
                .isEqualTo("weekly_digest:2026-W48");
    }

    @Test
    void aDayMovedWithinTheWeekDoesNotSendTheSameWeekTwice() {
        notifications.save(false, null, 3, "19:00", Map.of());
        at("2026-11-25T19:00:00Z"); // Wednesday of week 48
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);

        notifications.save(false, null, 7, "19:00", Map.of());
        at("2026-11-29T19:00:00Z"); // Sunday of the same week
        notifier.check();
        assertThat(ntfy.requests()).as("Sunday of week 48 is the same event").hasSize(1);

        at("2026-12-06T19:00:00Z"); // Sunday of week 49
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
    }

    @Test
    void theOwnersDayAndTimeDecideWhenTheWeekIsDue() {
        notifications.save(false, null, 3, "08:30", Map.of());
        at("2026-11-25T08:29:00Z");
        notifier.check();
        assertThat(ntfy.requests()).as("Wednesday before 08:30 is last week's due moment").hasSize(1);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("weekly_digest:2026-W47");

        at("2026-11-25T08:30:00Z");
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id desc limit 1").query(String.class).single()).isEqualTo("weekly_digest:2026-W48");
    }

    // ----- nothing to say, switches, no channel, failures

    @Test
    void nothingIsSentOrStoredWhenAllThreeCountsAreZeroButEachOneAloneSends() {
        counts = new WeeklyDigestNotifier.Counts(0, 0, 0);
        notifier.check();
        assertThat(ntfy.requests()).isEmpty();
        assertThat(sentRows()).isZero();

        int expected = 0;
        for (WeeklyDigestNotifier.Counts one : new WeeklyDigestNotifier.Counts[] {new WeeklyDigestNotifier.Counts(1, 0, 0),
                new WeeklyDigestNotifier.Counts(0, 1, 0), new WeeklyDigestNotifier.Counts(0, 0, 1)}) {
            counts = one;
            at(SUNDAY_EVENING.plus(Duration.ofDays(7L * ++expected)).toString());
            notifier.check();
            assertThat(ntfy.requests()).as(one.toString()).hasSize(expected);
        }
    }

    @Test
    void aWeekThatWasAllZeroAtTheDueMomentCanStillSendLaterThatWeekWhenSomethingWaits() {
        counts = new WeeklyDigestNotifier.Counts(0, 0, 0);
        notifier.check();
        counts = new WeeklyDigestNotifier.Counts(2, 0, 0);
        at("2026-12-01T09:00:00Z");

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(ntfy.requests().getFirst().body()).isEqualTo("2 transactions to sort.");
    }

    @Test
    void withTheKindSwitchedOffNothingIsSent() {
        notifications.save(false, Map.of(NotificationKind.WEEKLY_DIGEST, false));

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        assertThat(sentRows()).isZero();
    }

    @Test
    void withoutAChannelNothingIsSentAndNothingIsStored() {
        build("");

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        assertThat(sentRows()).isZero();
    }

    @Test
    void aFailedSendStoresNothingSoTheNextCheckOfTheSameWeekTriesAgain() {
        ntfy.answer(500);
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(sentRows()).isZero();

        ntfy.answer(200);
        at("2026-11-30T09:00:00Z");
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isEqualTo(1);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("weekly_digest:2026-W48");
    }

    @Test
    void aCheckThatFailsNeverThrowsAndLogsOnlyTheClassOfTheFailure() {
        countsFail = true;
        LogCapture log = LogCapture.open();
        try (log) {
            notifier.check();
        }

        assertThat(ntfy.requests()).isEmpty();
        String lines = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(lines).contains("IllegalStateException").doesNotContain("Corner Grocery").doesNotContain("1,234.56").doesNotContain("NL51XMPL0000000001");
    }

    @Test
    void aSuccessfulSendLogsNothingBeyondTheKindCode() {
        LogCapture log = LogCapture.open();
        try (log) {
            notifier.check();
        }

        String lines = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(lines).contains("weekly_digest").doesNotContain("transactions to sort").doesNotContain("Weekly to-do").doesNotContain("W48");
    }

    // ----- the due moments

    @Test
    void theNextDueMomentIsWorkedOutAcrossAWeekBoundaryAndOnTheDueDayBeforeAndAfterTheTime() {
        NotificationService.DigestSchedule sundayEvening = new NotificationService.DigestSchedule(7, LocalTime.of(19, 0));
        NotificationService.DigestSchedule mondayMorning = new NotificationService.DigestSchedule(1, LocalTime.of(7, 30));

        assertThat(next("2026-11-29T18:59:00Z", sundayEvening)).isEqualTo("2026-11-29T19:00Z");
        assertThat(next("2026-11-29T19:00:00Z", sundayEvening)).as("on the moment itself the next one is a week away").isEqualTo("2026-12-06T19:00Z");
        assertThat(next("2026-11-29T23:59:00Z", sundayEvening)).isEqualTo("2026-12-06T19:00Z");
        assertThat(next("2026-11-30T00:00:00Z", sundayEvening)).as("Monday: across the week boundary").isEqualTo("2026-12-06T19:00Z");
        assertThat(next("2026-11-29T23:00:00Z", mondayMorning)).isEqualTo("2026-11-30T07:30Z");
        assertThat(next("2026-11-30T07:30:00Z", mondayMorning)).isEqualTo("2026-12-07T07:30Z");
        assertThat(next("2026-12-31T12:00:00Z", sundayEvening)).as("across the year").isEqualTo("2027-01-03T19:00Z");
    }

    @Test
    void theLatestDueMomentIsThisWeeksWhenItHasComeElseLastWeeks() {
        NotificationService.DigestSchedule wednesday = new NotificationService.DigestSchedule(3, LocalTime.of(8, 0));

        assertThat(WeeklyDigestNotifier.latestDue(zoned("2026-11-25T08:00:00Z"), wednesday).toInstant()).isEqualTo(Instant.parse("2026-11-25T08:00:00Z"));
        assertThat(WeeklyDigestNotifier.latestDue(zoned("2026-11-25T07:59:00Z"), wednesday).toInstant()).isEqualTo(Instant.parse("2026-11-18T08:00:00Z"));
        assertThat(WeeklyDigestNotifier.latestDue(zoned("2026-11-29T23:00:00Z"), wednesday).toInstant()).isEqualTo(Instant.parse("2026-11-25T08:00:00Z"));
    }

    @Test
    void aWeekIsNamedByItsIsoWeekBasedYear() {
        assertThat(WeeklyDigestNotifier.subject(zoned("2027-01-03T19:00:00Z"))).as("3 January 2027 is still in week 53 of 2026").isEqualTo("weekly_digest:2026-W53");
        assertThat(WeeklyDigestNotifier.subject(zoned("2027-01-04T07:00:00Z"))).isEqualTo("weekly_digest:2027-W01");
    }

    private static ZonedDateTime zoned(String instant) {
        return Instant.parse(instant).atZone(ZoneOffset.UTC);
    }

    private static String next(String now, NotificationService.DigestSchedule schedule) {
        return WeeklyDigestNotifier.nextDue(zoned(now), schedule).toInstant().toString().replace(":00Z", "Z").replace("Z", "Z");
    }
}
