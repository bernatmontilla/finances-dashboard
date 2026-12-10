package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import finances.LogCapture;
import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A changed after-tax source address (issue #45): the values of the earlier source are set apart (not current, not in the history or the charts),
 * kept until the owner answers, and never deleted by a fetch. Fake sources on this machine; fictional amounts only.
 */
class AfterTaxSourceChangeTest {

    private static final String OTHER_PATH = "/other-after-tax.json";

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;
    AfterTaxStore store;
    /** The source as it was configured when the first values came in. */
    AfterTaxService before;
    /** The same installation after its address changed to another path. */
    AfterTaxService after;
    /** No address configured. */
    AfterTaxService none;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
        store = new AfterTaxStore(h.jdbc);
        before = serviceFor(source.url());
        after = serviceFor(source.alias(OTHER_PATH));
        none = serviceFor("");
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private AfterTaxService serviceFor(String url) {
        AfterTaxClient client = new AfterTaxClient(new AfterTaxToken(h.dataFolder), url, Duration.ofSeconds(5));
        return new AfterTaxService(client, store, Freshness.Limits.defaults(), h.clock, h.manager);
    }

    private void fetch(AfterTaxService service, String asOf, long cents) {
        source.answer(FakeAfterTaxSource.available(Instant.parse(asOf), cents));
        assertThat(service.test()).isEqualTo(AfterTaxService.TestResult.OK);
    }

    /** Three values of the first source, on the 2nd, 3rd and 4th of January 2026 (the newest is 1,234.56). */
    private void threeValuesBefore() {
        fetch(before, "2026-01-02T12:00:00Z", 100_000);
        fetch(before, "2026-01-03T12:00:00Z", 110_000);
        fetch(before, "2026-01-04T12:00:00Z", 123_456);
    }

    private long count(String sql) {
        return h.jdbc.sql(sql).query(Long.class).single();
    }

    // ----- the fetch list (issue #625)

    @Test
    void aFetchOfAnEarlierAddressIsMarkedAndOneOfTheCurrentAddressIsNot() {
        threeValuesBefore();
        fetch(after, "2026-01-05T12:00:00Z", 130_000);

        List<AfterTaxFetchRow> fetches = after.recentFetches(10);

        assertThat(fetches).extracting(AfterTaxFetchRow::earlierSource).containsExactly(false, true, true, true);
        assertThat(before.recentFetches(10)).as("seen from the old address, only the newest fetch is of another one")
                .extracting(AfterTaxFetchRow::earlierSource).containsExactly(true, false, false, false);
    }

    @Test
    void aFetchRecordFromBeforeTheColumnExistedReadsAsTheCurrentSourceAndIsStampedAtStart() {
        h.jdbc.sql("insert into after_tax_fetch (started_at, finished_at, trigger, outcome) values ('2026-01-02T12:00:00Z', '2026-01-02T12:00:01Z', 'scheduled', 'ok')").update();

        assertThat(after.recentFetches(10)).extracting(AfterTaxFetchRow::earlierSource).containsExactly(false);

        after.claimUnmarked();

        assertThat(count("select count(*) from after_tax_fetch where source_fingerprint is null")).isZero();
        assertThat(after.recentFetches(10)).extracting(AfterTaxFetchRow::earlierSource).containsExactly(false);
        assertThat(none.recentFetches(10)).as("with no address nothing is marked").extracting(AfterTaxFetchRow::earlierSource).containsExactly(false);
    }

    @Test
    void sameSourceStopsMarkingTheEarlierFetchesAndNothingIsDeleted() {
        threeValuesBefore();
        fetch(after, "2026-01-05T12:00:00Z", 130_000);
        assertThat(count("select count(*) from after_tax_fetch")).isEqualTo(4);

        after.keepOldHistory();

        assertThat(after.recentFetches(10)).extracting(AfterTaxFetchRow::earlierSource).containsOnly(false);
        assertThat(count("select count(*) from after_tax_fetch")).isEqualTo(4);
    }

    @Test
    void removingTheOldHistoryLeavesTheFetchRecordsAndTheirMark() {
        threeValuesBefore();
        fetch(after, "2026-01-05T12:00:00Z", 130_000);

        after.removeOldHistory();

        assertThat(count("select count(*) from after_tax_fetch")).isEqualTo(4);
        assertThat(after.recentFetches(10)).extracting(AfterTaxFetchRow::earlierSource).containsExactly(false, true, true, true);
    }

    @Test
    void theFingerprintOfAFetchIsNeverInTheRecordTheFetchListReads() {
        threeValuesBefore();

        assertThat(AfterTaxFetchRow.class.getRecordComponents()).extracting(c -> c.getName()).doesNotContain("sourceFingerprint", "fingerprint");
    }

    // ----- upgrade and start

    @Test
    void valuesStoredBeforeTheUpgradeCountAsTheCurrentSourceAndAreStampedAtTheFirstStartWithAnAddress() {
        h.jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, mismatch) values "
                + "('2026-01-02T12:00:00Z', '2026-01-02T12:00:00Z', 100000, 0), ('2026-01-03T12:00:00Z', '2026-01-03T12:00:00Z', 123456, 0)").update();

        assertThat(after.current()).as("not stamped yet counts as current").hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(123456));
        assertThat(after.sourceChange()).isEmpty();

        assertThat(after.claimUnmarked()).isEqualTo(2);

        assertThat(count("select count(*) from after_tax_value where source_fingerprint is null")).isZero();
        assertThat(after.current()).isPresent();
        assertThat(after.history()).hasSize(2);
        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.claimUnmarked()).as("a second start stamps nothing more").isZero();
    }

    @Test
    void withNoAddressNothingIsStampedAndNothingIsSetApart() {
        h.jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, mismatch, source_fingerprint) values "
                + "('2026-01-02T12:00:00Z', '2026-01-02T12:00:00Z', 100000, 0, null), ('2026-01-03T12:00:00Z', '2026-01-03T12:00:00Z', 123456, 0, ?)")
                .param("a".repeat(64)).update();

        assertThat(none.claimUnmarked()).isZero();

        assertThat(count("select count(*) from after_tax_value where source_fingerprint is null")).isEqualTo(1);
        assertThat(none.sourceChange()).isEmpty();
        assertThat(none.history()).hasSize(2);
        assertThat(none.everyValue()).extracting(AfterTaxService.StoredValue::setApart).containsExactly(false, false);
    }

    @Test
    void aBackupFromBeforeTheColumnExistedIsStampedWithTheCurrentAddressAfterARestore() {
        threeValuesBefore();
        h.jdbc.sql("update after_tax_value set source_fingerprint = null").update(); // what a restored V55 backup looks like once migrated

        assertThat(before.claimUnmarked()).isEqualTo(3);

        assertThat(before.sourceChange()).isEmpty();
        assertThat(before.history()).hasSize(3);
    }

    // ----- the address changes

    @Test
    void afterTheAddressChangesNothingOldIsCurrentOrInAnyHistoryAndTheHeadlineHasNoValue() {
        threeValuesBefore();
        assertThat(before.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(123_456));

        assertThat(after.current()).isEmpty();
        assertThat(after.history()).isEmpty();
        assertThat(after.dailyHistory(ZoneOffset.UTC)).isEmpty();
        assertThat(after.dailyGross(ZoneOffset.UTC)).isEmpty();
        assertThat(after.dailyReserved(ZoneOffset.UTC)).isEmpty();
        assertThat(after.standing()).as("no value yet is not stale").isEmpty();
        assertThat(after.sourceChange()).hasValueSatisfying(change -> {
            assertThat(change.count()).isEqualTo(3);
            assertThat(change.first()).isEqualTo(Instant.parse("2026-01-02T12:00:00Z"));
            assertThat(change.last()).isEqualTo(Instant.parse("2026-01-04T12:00:00Z"));
        });
        assertThat(count("select count(*) from after_tax_value")).as("kept in the database").isEqualTo(3);
    }

    @Test
    void theFirstAnswerOfTheNewSourceIsCurrentEvenWhenItsMomentIsOlderAndNoOlderThanKnownNoteIsWritten() {
        threeValuesBefore();

        fetch(after, "2026-01-01T08:00:00Z", 50_000);

        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(50_000));
        assertThat(after.history()).hasSize(1);
        assertThat(after.recentFetches(1).getFirst().reason()).isNull();
        assertThat(count("select count(*) from after_tax_fetch where reason = 'older_than_known'")).isZero();
    }

    @Test
    void anAnswerOfTheNewSourceEqualToASetApartValueIsStoredAgain() {
        threeValuesBefore();

        fetch(after, "2026-01-04T12:00:00Z", 123_456);

        assertThat(count("select count(*) from after_tax_value")).isEqualTo(4);
        assertThat(after.history()).hasSize(1);
        assertThat(after.sourceChange()).hasValueSatisfying(change -> assertThat(change.count()).isEqualTo(3));
    }

    @Test
    void aFetchNeverDeletesASetApartValueOrItsLines() {
        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-01-02T12:00:00Z")));
        assertThat(before.test()).isEqualTo(AfterTaxService.TestResult.OK);
        long reservedBefore = count("select count(*) from after_tax_reserved");
        assertThat(reservedBefore).isEqualTo(2);

        fetch(after, "2026-01-05T12:00:00Z", 99_000);
        fetch(after, "2026-01-06T12:00:00Z", 98_000);

        assertThat(count("select count(*) from after_tax_value where source_fingerprint is not null")).isEqualTo(3);
        assertThat(count("select count(*) from after_tax_reserved")).isEqualTo(reservedBefore);
        assertThat(after.sourceChange()).hasValueSatisfying(change -> assertThat(change.count()).isEqualTo(1));
    }

    @Test
    void theExportListsEveryValueWithItsFlag() {
        threeValuesBefore();
        fetch(after, "2026-01-05T12:00:00Z", 99_000);

        assertThat(after.everyValue()).extracting(entry -> entry.value().availableCents() + "/" + entry.setApart())
                .containsExactly("100000/true", "110000/true", "123456/true", "99000/false");
        assertThat(before.everyValue()).extracting(AfterTaxService.StoredValue::setApart).containsExactly(false, false, false, true);
    }

    // ----- the owner answers

    @Test
    void sameSourceMakesTheOldValuesCurrentAgainAndASecondAnswerChangesNothing() {
        threeValuesBefore();

        assertThat(after.keepOldHistory()).isEqualTo(3);

        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(123_456));
        assertThat(after.history()).hasSize(3);
        assertThat(after.dailyHistory(ZoneOffset.UTC)).hasSize(3);
        assertThat(after.keepOldHistory()).isZero();
        assertThat(count("select count(*) from after_tax_value")).isEqualTo(3);
    }

    @Test
    void sameSourceListsAnAnswerOnceWhenTheNewSourceReceivedItAgainAndKeepsTheOlderRowWithItsLines() {
        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-01-02T12:00:00Z")));
        assertThat(before.test()).isEqualTo(AfterTaxService.TestResult.OK);
        long olderId = before.history().get(0).id();
        fetch(before, "2026-01-03T12:00:00Z", 110_000);
        // The address changes and the new source gives the same answer as the first one again, lines included.
        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-01-02T12:00:00Z")));
        assertThat(after.test()).isEqualTo(AfterTaxService.TestResult.OK);
        assertThat(count("select count(*) from after_tax_value")).isEqualTo(3);
        assertThat(count("select count(*) from after_tax_reserved")).isEqualTo(4);

        assertThat(after.keepOldHistory()).isEqualTo(2);

        assertThat(after.history()).hasSize(2);
        assertThat(after.history().get(0).id()).isEqualTo(olderId);
        assertThat(after.history().get(0).reserved()).hasSize(2);
        assertThat(after.everyValue()).hasSize(2).extracting(AfterTaxService.StoredValue::setApart).containsOnly(false);
        assertThat(count("select count(*) from after_tax_value")).isEqualTo(2);
        assertThat(count("select count(*) from after_tax_reserved")).isEqualTo(2);
        assertThat(count("select count(*) from after_tax_reserved where value_id not in (select id from after_tax_value)")).isZero();
    }

    @Test
    void sameSourceKeepsAnswerOfTheNewSourceThatNoSetApartValueMatches() {
        threeValuesBefore();
        fetch(after, "2026-01-05T12:00:00Z", 99_000);
        fetch(after, "2026-01-04T12:00:00Z", 123_457);

        assertThat(after.keepOldHistory()).isEqualTo(3);

        assertThat(after.history()).extracting(AfterTaxValue::availableCents).containsExactly(100_000L, 110_000L, 123_456L, 99_000L, 123_457L);
    }

    @Test
    void sameSourceNeverChangesTheValueShownWhenTwoAnswersShareAMoment() {
        threeValuesBefore();
        fetch(after, "2026-01-04T12:00:00Z", 123_457);
        fetch(after, "2026-01-04T12:00:00Z", 123_456);
        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(123_456));

        after.keepOldHistory();

        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(123_456));
    }

    @Test
    void sameSourceNeverChangesTheValueShownWhenTheSetApartValuesHoldTwoAnswersForTheMomentOfTheNewOne() {
        fetch(before, "2026-01-04T12:00:00Z", 100_000);
        fetch(before, "2026-01-04T12:00:00Z", 200_000);
        fetch(after, "2026-01-04T12:00:00Z", 100_000);
        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(100_000));
        assertThat(count("select count(*) from after_tax_value")).isEqualTo(3);

        after.keepOldHistory();

        assertThat(after.current()).hasValueSatisfying(v -> assertThat(v.availableCents()).isEqualTo(100_000));
    }

    @Test
    void removingDeletesOnlyWhatIsSetApartWithItsLinesAndLeavesTheCurrentSourceAndTheFetchesAlone() {
        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-01-02T12:00:00Z")));
        assertThat(before.test()).isEqualTo(AfterTaxService.TestResult.OK);
        fetch(before, "2026-01-03T12:00:00Z", 110_000);
        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-01-05T12:00:00Z")));
        assertThat(after.test()).isEqualTo(AfterTaxService.TestResult.OK);
        long fetches = count("select count(*) from after_tax_fetch");

        assertThat(after.removeOldHistory()).isEqualTo(2);

        assertThat(count("select count(*) from after_tax_value")).isEqualTo(1);
        assertThat(count("select count(*) from after_tax_reserved")).as("the lines of the current source stay, the others went").isEqualTo(2);
        assertThat(count("select count(*) from after_tax_reserved where value_id not in (select id from after_tax_value)")).isZero();
        assertThat(count("select count(*) from after_tax_fetch")).isEqualTo(fetches);
        assertThat(after.current()).isPresent();
        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.removeOldHistory()).as("nothing set apart: nothing deleted").isZero();
        assertThat(count("select count(*) from after_tax_value")).isEqualTo(1);
    }

    @Test
    void removingAfterSameSourceWasChosenInBetweenDeletesNothing() {
        threeValuesBefore();
        after.keepOldHistory();

        assertThat(after.removeOldHistory()).isZero();

        assertThat(count("select count(*) from after_tax_value")).isEqualTo(3);
    }

    @Test
    void withNoAddressNeitherAnswerDoesAnything() {
        threeValuesBefore();

        assertThat(none.keepOldHistory()).isZero();
        assertThat(none.removeOldHistory()).isZero();

        assertThat(count("select count(*) from after_tax_value")).isEqualTo(3);
    }

    // ----- logs

    @Test
    void neitherTheFingerprintNorTheHostReachesTheLogWhileStartingFetchingKeepingAndRemoving() throws Exception {
        String fingerprint = new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(OTHER_PATH), Duration.ofSeconds(5)).sourceFingerprint().orElseThrow();
        String oldFingerprint = new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), Duration.ofSeconds(5)).sourceFingerprint().orElseThrow();
        LogCapture appender = LogCapture.open();
        try (appender) {
            threeValuesBefore();
            after.claimAtStart();
            fetch(after, "2026-01-05T12:00:00Z", 99_000);
            after.removeOldHistory();
            threeValuesBefore();
            after.keepOldHistory();
        }

        List<String> logged = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (event.getLoggerName().startsWith("com.sun.net.httpserver")) {
                continue;
            }
            logged.add(event.getFormattedMessage());
            for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
                logged.add(proxy.getMessage());
            }
        }
        String all = String.join("\n", logged);
        assertThat(all).contains("After-tax fetch finished");
        assertThat(all).doesNotContain(fingerprint).doesNotContain(oldFingerprint).doesNotContain(fingerprint.substring(0, 12))
                .doesNotContain("127.0.0.1").doesNotContain(OTHER_PATH).doesNotContain(FakeAfterTaxSource.PATH);
    }
}
