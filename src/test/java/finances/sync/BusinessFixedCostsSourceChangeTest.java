package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import finances.LogCapture;
import finances.money.Freshness;
import finances.outbound.BusinessFixedCostsClient;
import finances.outbound.BusinessFixedCostsToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A changed business-fixed-costs source address (issue #626): the list of the earlier source is set apart (not shown as current, no age, nothing
 * stale), the new source's first answer replaces it, and "same source" brings it back. Fake sources on this machine; fictional data only.
 */
class BusinessFixedCostsSourceChangeTest {

    private static final String OTHER_PATH = "/other-business-fixed-costs.json";
    private static final Instant AS_OF = Instant.parse("2026-11-26T06:00:00Z");

    @TempDir
    Path folder;

    BankHarness h;
    FakeBusinessFixedCostsSource source;
    BusinessFixedCostsStore store;
    /** The source as it was configured when the list was stored. */
    BusinessFixedCostsService before;
    /** The same installation after its address changed to another path. */
    BusinessFixedCostsService after;
    /** No address configured. */
    BusinessFixedCostsService none;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeBusinessFixedCostsSource();
        store = new BusinessFixedCostsStore(h.jdbc);
        before = serviceFor(source.url());
        after = serviceFor(source.alias(OTHER_PATH));
        none = serviceFor("");
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private BusinessFixedCostsService serviceFor(String url) {
        BusinessFixedCostsClient client = new BusinessFixedCostsClient(new BusinessFixedCostsToken(h.dataFolder), url, Duration.ofSeconds(5));
        return new BusinessFixedCostsService(client, store, Freshness.Limits.defaults(), h.clock, h.manager);
    }

    private void fetch(BusinessFixedCostsService service, Instant asOf, String... costs) {
        source.answerCosts(asOf, costs);
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);
    }

    private static String rent() {
        return FakeBusinessFixedCostsSource.cost("fc-1", "Office rent", 100000, "monthly", "2026-12-01", "Example Landlord");
    }

    private static String insurance() {
        return FakeBusinessFixedCostsSource.cost("fc-2", "Liability insurance", 123456, "yearly", "2027-01-15");
    }

    private long count(String sql) {
        return h.jdbc.sql(sql).query(Long.class).single();
    }

    // ----- what is set apart

    @Test
    void theSameAddressShowsTheListWithItsAgeAndNoNotice() {
        fetch(before, AS_OF, rent(), insurance());

        assertThat(before.costs()).hasSize(2);
        assertThat(before.appliedAsOf()).contains(AS_OF);
        assertThat(before.sourceChange()).isEmpty();
    }

    @Test
    void anotherPathSetsTheListApartAndShowsNoAgeAndNothingStale() {
        fetch(before, AS_OF, rent(), insurance());

        assertThat(after.costs()).isEmpty();
        assertThat(after.appliedAsOf()).isEmpty();
        assertThat(after.standing()).isEmpty();
        assertThat(after.sourceChange()).hasValueSatisfying(change -> {
            assertThat(change.count()).isEqualTo(2);
            assertThat(change.asOf()).isEqualTo(AS_OF);
        });
        assertThat(count("select count(*) from business_fixed_cost")).as("nothing is deleted").isEqualTo(2);
    }

    @Test
    void anotherHostOrSchemeIsAnotherSourceToo() {
        fetch(before, AS_OF, rent());
        BusinessFixedCostsService otherHost = serviceFor(source.url().replace("127.0.0.1", "localhost"));

        assertThat(otherHost.sourceChange()).isPresent();
        assertThat(otherHost.costs()).isEmpty();
    }

    @Test
    void aTrailingSlashIsAnotherPath() {
        fetch(before, AS_OF, rent());

        assertThat(serviceFor(source.url() + "/").sourceChange()).isPresent();
    }

    @Test
    void anEmptyStoredListIsSetApartToo() {
        fetch(before, AS_OF);

        assertThat(after.sourceChange()).hasValueSatisfying(change -> assertThat(change.count()).isZero());
    }

    @Test
    void withNoAddressNothingIsSetApartOrMarked() {
        fetch(before, AS_OF, rent());

        assertThat(none.sourceChange()).isEmpty();
        assertThat(none.recentFetches(10)).noneMatch(BusinessFixedCostsFetchRow::earlierSource);
        none.claimUnmarked();
        assertThat(count("select count(*) from business_fixed_costs_state where source_fingerprint is null")).isZero();
    }

    // ----- the new source answers

    @Test
    void theNewSourcesFirstAnswerReplacesTheListEvenWhenItIsOlderAndIsNotAnOlderAnswer() {
        fetch(before, AS_OF, rent(), insurance());

        fetch(after, AS_OF.minusSeconds(3600), insurance());

        assertThat(after.costs()).extracting(BusinessFixedCost::id).containsExactly("fc-2");
        assertThat(after.appliedAsOf()).contains(AS_OF.minusSeconds(3600));
        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.recentFetches(1).getFirst().olderNote()).isFalse();
        assertThat(count("select count(*) from business_fixed_cost")).isEqualTo(1);
    }

    @Test
    void aLaterOlderAnswerOfTheNewSourceIsStillRecordedAsOlder() {
        fetch(before, AS_OF, rent());
        fetch(after, AS_OF.minusSeconds(3600), insurance());

        fetch(after, AS_OF.minusSeconds(7200), rent());

        assertThat(after.recentFetches(1).getFirst().olderNote()).isTrue();
        assertThat(after.costs()).extracting(BusinessFixedCost::id).containsExactly("fc-2");
    }

    @Test
    void aFailedFetchOfTheNewSourceKeepsTheListSetApartAndNothingStale() {
        fetch(before, AS_OF, rent());
        source.answer(500, "");

        assertThat(after.test()).isEqualTo(BusinessFixedCostsService.Result.FAILED);

        assertThat(after.sourceChange()).isPresent();
        assertThat(after.standing()).isEmpty();
        assertThat(after.costs()).isEmpty();
    }

    // ----- same source

    @Test
    void sameSourceBringsTheListAndItsAgeBackAndASecondCallChangesNothing() {
        fetch(before, AS_OF, rent(), insurance());

        after.keepOldList();
        after.keepOldList();

        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.costs()).hasSize(2);
        assertThat(after.appliedAsOf()).contains(AS_OF);
        assertThat(count("select count(*) from business_fixed_cost")).isEqualTo(2);
        assertThat(after.recentFetches(10)).noneMatch(BusinessFixedCostsFetchRow::earlierSource);
    }

    // ----- the fetch list

    @Test
    void fetchesMadeFromTheEarlierAddressAreMarkedAndTheCurrentOnesAndOldUnstampedOnesAreNot() {
        fetch(before, AS_OF, rent());
        source.answer(500, "");
        before.test(); // a failed fetch is stamped too
        store.insertFetch(new BusinessFixedCostsFetchRow(AS_OF, AS_OF, "scheduled", "ok", null, null, AS_OF, 0, false)); // from before V60: no stamp
        fetch(after, AS_OF.plusSeconds(60), insurance());

        List<BusinessFixedCostsFetchRow> fetches = after.recentFetches(10);

        assertThat(fetches).hasSize(4);
        assertThat(fetches.get(0).earlierSource()).as("the newest, from the current address").isFalse();
        assertThat(fetches.get(1).earlierSource()).as("an unstamped record reads as the current source").isFalse();
        assertThat(fetches.get(2).earlierSource()).as("the failed fetch of the earlier address").isTrue();
        assertThat(fetches.get(3).earlierSource()).isTrue();
        assertThat(before.recentFetches(10).stream().filter(BusinessFixedCostsFetchRow::earlierSource)).as("the earlier address sees the new fetch as earlier").hasSize(1);
    }

    // ----- the claim

    @Test
    void theClaimStampsWhatIsNotStampedYetSoItCountsAsTheCurrentSourcesAndNothingIsSetApart() {
        fetch(before, AS_OF, rent());
        h.jdbc.sql("update business_fixed_costs_state set source_fingerprint = null").update();
        h.jdbc.sql("update business_fixed_costs_fetch set source_fingerprint = null").update();

        assertThat(after.sourceChange()).as("unstamped counts as current").isEmpty();
        assertThat(after.costs()).hasSize(1);
        after.claimAtStart();

        assertThat(count("select count(*) from business_fixed_costs_state where source_fingerprint is null")).isZero();
        assertThat(count("select count(*) from business_fixed_costs_fetch where source_fingerprint is null")).isZero();
        assertThat(after.sourceChange()).isEmpty();
        assertThat(before.sourceChange()).as("the old address is another source now").isPresent();
    }

    // ----- logs

    @Test
    void neitherTheFingerprintNorTheHostReachesTheLog() throws Exception {
        String fingerprint = new BusinessFixedCostsClient(new BusinessFixedCostsToken(h.dataFolder), source.url(OTHER_PATH), Duration.ofSeconds(5))
                .sourceFingerprint().orElseThrow();
        String oldFingerprint = new BusinessFixedCostsClient(new BusinessFixedCostsToken(h.dataFolder), source.url(), Duration.ofSeconds(5))
                .sourceFingerprint().orElseThrow();
        LogCapture appender = LogCapture.open();
        try (appender) {
            fetch(before, AS_OF, rent());
            after.claimAtStart();
            fetch(after, AS_OF.plusSeconds(60), insurance());
            fetch(before, AS_OF.plusSeconds(120), rent());
            after.keepOldList();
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
        assertThat(all).contains("Business-fixed-costs fetch").contains("The business-fixed-costs source was kept as the same one.");
        assertThat(all).doesNotContain(fingerprint).doesNotContain(oldFingerprint).doesNotContain(fingerprint.substring(0, 12))
                .doesNotContain("127.0.0.1").doesNotContain(OTHER_PATH).doesNotContain(FakeBusinessFixedCostsSource.PATH);
    }
}
