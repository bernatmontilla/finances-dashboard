package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import finances.LogCapture;
import finances.accounts.Scope;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Rhythm;
import finances.outbound.BusinessFixedCostsClient;
import finances.outbound.BusinessFixedCostsToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The business-fixed-costs source (issue #175) against a fake source on this machine that serves valid, invalid, slow and failing answers:
 * what is requested, what is stored, what is kept when something goes wrong, and that a slow source never delays anything else. The costs
 * are shown only: the owner's own fixed costs are never touched. Fictional data only.
 */
class BusinessFixedCostsServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-11-26T06:00:00Z");
    private static final String TOKEN = "fictional-token-0123456789";

    @TempDir
    Path folder;

    BankHarness h;
    FakeBusinessFixedCostsSource source;
    BusinessFixedCostsStore store;
    BusinessFixedCostsService service;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeBusinessFixedCostsSource();
        store = new BusinessFixedCostsStore(h.jdbc);
        service = serviceFor(source.url(), Duration.ofSeconds(5), Freshness.Limits.defaults());
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private BusinessFixedCostsService serviceFor(String url, Duration timeout, Freshness.Limits limits) {
        BusinessFixedCostsClient client = new BusinessFixedCostsClient(new BusinessFixedCostsToken(h.dataFolder), url, timeout);
        return new BusinessFixedCostsService(client, store, limits, h.clock, h.manager);
    }

    private void writeToken(String content) throws IOException {
        Path secrets = h.folder.resolve("secrets");
        Files.createDirectories(secrets);
        Files.writeString(secrets.resolve("business-fixed-costs-token"), content);
    }

    private void awaitIdle() throws InterruptedException {
        for (int i = 0; i < 300 && !service.idle(); i++) {
            Thread.sleep(50);
        }
        assertThat(service.idle()).isTrue();
    }

    private static String rent() {
        return FakeBusinessFixedCostsSource.cost("fc-1", "Office rent", 100000, "monthly", "2026-12-01", "Example Landlord");
    }

    private static String insurance() {
        return FakeBusinessFixedCostsSource.cost("fc-2", "Liability insurance", 123456, "yearly", "2027-01-15");
    }

    private static String telecom() {
        return FakeBusinessFixedCostsSource.cost("fc-3", "Business phone", 2500, "quarterly", "2026-11-20", "Example Telecom");
    }

    private void answer(String... costs) {
        source.answerCosts(AS_OF, costs);
    }

    // ----- the request

    @Test
    void theRequestIsAGetWithNoQueryAndNoBodyAndTheTokenOnlyWhenThereIsOne() throws Exception {
        answer(rent());

        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        assertThat(source.requests()).hasSize(1);
        FakeBusinessFixedCostsSource.Request request = source.requests().getFirst();
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.path()).isEqualTo(FakeBusinessFixedCostsSource.PATH);
        assertThat(request.query()).isNull();
        assertThat(request.body()).isEmpty();
        assertThat(request.header("Accept")).isEqualTo("application/json");
        assertThat(request.header("Authorization")).isNull();
        assertThat(service.tokenPresent()).isFalse();
    }

    @Test
    void aTokenFileIsSentAsABearerTokenStrippedAndAnEmptyOneSendsNoAuthorization() throws Exception {
        writeToken("  " + TOKEN + "\n");
        answer();

        service.test();

        assertThat(source.requests().getFirst().header("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(service.tokenPresent()).isTrue();
        writeToken("\n");
        service.test();
        assertThat(source.requests().get(1).header("Authorization")).isNull();
    }

    @Test
    void aTokenThatCannotBeSentAsItIsMakesNoRequestAndIsRecorded() throws Exception {
        for (String token : List.of("first\nsecond", "tab\there", "bell\u0007", "café", "two words")) {
            writeToken(token);

            assertThat(service.test()).as(token).isEqualTo(BusinessFixedCostsService.Result.FAILED);

            assertThat(service.lastFailure()).isEqualTo("token_unreadable");
        }
        assertThat(source.requests()).as("nothing was sent").isEmpty();
    }

    @Test
    void withoutAConfiguredSourceNothingIsRequestedStoredOrFailing() {
        BusinessFixedCostsService none = serviceFor("", Duration.ofSeconds(5), Freshness.Limits.defaults());

        none.start(BusinessFixedCostsService.Trigger.SCHEDULED);
        none.start(BusinessFixedCostsService.Trigger.USER);

        assertThat(none.configured()).isFalse();
        assertThat(none.test()).isEqualTo(BusinessFixedCostsService.Result.NOT_CONFIGURED);
        assertThat(none.recentFetches(10)).isEmpty();
        assertThat(none.costs()).isEmpty();
        assertThat(none.standing()).isEmpty();
        assertThat(none.lastFailure()).isNull();
        assertThat(source.requests()).isEmpty();
    }

    // ----- storing

    @Test
    void aValidAnswerIsStoredWithEveryFieldAndTheFetchIsRecorded() {
        answer(rent(), insurance(), telecom());

        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        assertThat(service.costs()).containsExactly(
                new BusinessFixedCost("fc-3", "Business phone", 2500, Rhythm.QUARTERLY, LocalDate.parse("2026-11-20"), "Example Telecom"),
                new BusinessFixedCost("fc-2", "Liability insurance", 123456, Rhythm.YEARLY, LocalDate.parse("2027-01-15"), null),
                new BusinessFixedCost("fc-1", "Office rent", 100000, Rhythm.MONTHLY, LocalDate.parse("2026-12-01"), "Example Landlord"));
        assertThat(service.appliedAsOf()).contains(AS_OF);
        assertThat(service.recentFetches(10)).singleElement().satisfies(row -> {
            assertThat(row.ok()).isTrue();
            assertThat(row.trigger()).isEqualTo("test");
            assertThat(row.stored()).isEqualTo(3);
            assertThat(row.asOf()).isEqualTo(AS_OF);
            assertThat(row.olderNote()).isFalse();
        });
        assertThat(service.standing()).isEmpty();
    }

    @Test
    void theSameAnswerTwiceStoresEachCostOnce() {
        answer(rent(), insurance());
        service.test();
        service.test();

        assertThat(service.costs()).hasSize(2);
        assertThat(h.count("select count(*) from business_fixed_cost")).isEqualTo(2);
    }

    @Test
    void aChangedAnswerReplacesTheWholeListAndAnEmptyListEmptiesIt() {
        answer(rent(), insurance(), telecom());
        service.test();

        source.answerCosts(Instant.parse("2026-11-26T08:00:00Z"), FakeBusinessFixedCostsSource.cost("fc-1", "Office rent", 105000, "monthly", "2026-12-01"));
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        assertThat(service.costs()).singleElement().satisfies(cost -> {
            assertThat(cost.id()).isEqualTo("fc-1");
            assertThat(cost.amountCents()).isEqualTo(105000);
            assertThat(cost.counterparty()).as("the counterparty went with the old answer").isNull();
        });

        source.answerCosts(Instant.parse("2026-11-26T09:00:00Z"));
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        assertThat(service.costs()).isEmpty();
        assertThat(service.appliedAsOf()).contains(Instant.parse("2026-11-26T09:00:00Z"));
        assertThat(service.lastFailure()).isNull();
        assertThat(service.recentFetches(1).getFirst().ok()).isTrue();
        assertThat(service.standing()).isEmpty();
    }

    @Test
    void anAnswerOlderThanTheStoredOneChangesNothingIsRecordedAsGoodWithANoteAndIsNotStale() {
        answer(rent(), insurance());
        service.test();
        source.answerCosts(Instant.parse("2026-11-26T05:00:00Z"), telecom());

        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        assertThat(service.costs()).extracting(BusinessFixedCost::id).containsExactlyInAnyOrder("fc-1", "fc-2");
        assertThat(service.appliedAsOf()).contains(AS_OF);
        assertThat(service.recentFetches(1).getFirst()).satisfies(row -> {
            assertThat(row.ok()).isTrue();
            assertThat(row.olderNote()).isTrue();
            assertThat(row.stored()).isZero();
        });
        assertThat(service.lastFailure()).isNull();
        assertThat(service.standing()).isEmpty();
    }

    @Test
    void theOwnersFixedCostsAreNeverReadOrWritten() {
        h.fixedCosts.create("Own office rent", Scope.BUSINESS, Money.eur(90000), Rhythm.MONTHLY, LocalDate.parse("2026-11-01"), "", "", null, null);
        String before = h.jdbc.sql("select group_concat(id || name || amount_cents || scope || rhythm || first_due, ';') from fixed_cost")
                .query(String.class).single();
        var summary = h.fixedCosts.summary(Scope.BUSINESS);
        answer(rent(), insurance());

        service.test();
        service.test();

        assertThat(h.jdbc.sql("select group_concat(id || name || amount_cents || scope || rhythm || first_due, ';') from fixed_cost")
                .query(String.class).single()).isEqualTo(before);
        assertThat(h.fixedCosts.summary(Scope.BUSINESS)).isEqualTo(summary);
    }

    // ----- age and stale

    @Test
    void whatIsStoredIsFreshAtExactlyFortyEightHoursAndStaleOneSecondLater() {
        source.answerCosts(NOW.minus(Duration.ofHours(48)), rent());
        service.test();

        assertThat(service.standing()).as("exactly 48 hours").isEmpty();

        h.clock.set(NOW.plusSeconds(1));

        assertThat(service.standing()).hasValueSatisfying(stale -> assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_OLD));
    }

    @Test
    void anAsOfFiveMinutesAheadIsAcceptedWithAgeZeroAndOneSecondMoreIsRefused() {
        source.answerCosts(NOW.plusSeconds(300), rent());

        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);
        assertThat(service.standing()).isEmpty();

        source.answerCosts(NOW.plusSeconds(301), insurance());

        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.FAILED);
        assertThat(service.lastFailure()).isEqualTo("as_of_in_future");
        assertThat(service.costs()).extracting(BusinessFixedCost::id).containsExactly("fc-1");
    }

    @Test
    void theLimitComesFromItsOwnSetting() {
        source.answerCosts(NOW.minus(Duration.ofHours(13)), rent());
        BusinessFixedCostsService strict = serviceFor(source.url(), Duration.ofSeconds(5), new Freshness.Limits(36, 14, 45, 100, 100, 48, 48, 12));

        strict.test();

        assertThat(strict.standing()).hasValueSatisfying(stale -> assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_OLD));
        assertThat(service.standing()).as("the default limit is 48 hours").isEmpty();
    }

    @Test
    void aFailureBeforeAnythingWasStoredShowsNothingStale() {
        source.answer(500, "");

        service.test();

        assertThat(service.lastFailure()).isEqualTo("status");
        assertThat(service.standing()).as("there is no figure to be stale yet").isEmpty();
        assertThat(service.costs()).isEmpty();
    }

    @Test
    void everyKindOfInvalidAnswerChangesNothingAndShowsStaleWithItsReason() throws Exception {
        answer(rent(), insurance());
        service.test();
        BusinessFixedCostsService quick = serviceFor(source.url(), Duration.ofMillis(700), Freshness.Limits.defaults());
        String asOf = "2026-11-26T09:00:00Z";
        String good = "[" + telecom() + "]";
        record Case(String code, String body, int status) {
        }
        List<Case> cases = List.of(
                new Case("status", "{}", 500),
                new Case("not_json", "this is not json", 200),
                new Case("not_json", "{\"contract_version\": 1, \"contract_version\": 1}", 200),
                new Case("missing_field", "{\"contract_version\": 1, \"currency\": \"EUR\", \"fixed_costs\": []}", 200),
                new Case("missing_field", "{\"contract_version\": 1, \"as_of\": \"" + asOf + "\", \"currency\": \"EUR\"}", 200),
                new Case("negative_amount", body(asOf, "EUR", 1, "[" + item("a", "-1", "monthly") + "]"), 200),
                new Case("not_an_integer", body(asOf, "EUR", 1, "[" + item("a", "12.34", "monthly") + "]"), 200),
                new Case("rhythm", body(asOf, "EUR", 1, "[" + item("a", "5", "weekly") + "]"), 200),
                new Case("currency", body(asOf, "USD", 1, good), 200),
                new Case("version", body(asOf, "EUR", 2, good), 200),
                new Case("duplicate_id", body(asOf, "EUR", 1, "[" + item("a", "5", "monthly") + "," + item("a", "6", "monthly") + "]"), 200),
                new Case("id_too_long", body(asOf, "EUR", 1, "[" + item("x".repeat(101), "5", "monthly") + "]"), 200),
                new Case("as_of_in_future", body("2026-11-26T12:05:01Z", "EUR", 1, good), 200));
        for (Case c : cases) {
            source.answer(c.status(), c.body());
            service = quick;
            changesNothingAndShowsStale(c.code());
        }
        source.redirectTo(source.url("/elsewhere"));
        changesNothingAndShowsStale("status");
        source.answerTooLarge();
        changesNothingAndShowsStale("too_large");
        source.hang();
        changesNothingAndShowsStale("timeout");
    }

    private static String item(String id, String amount, String rhythm) {
        return "{\"id\": \"" + id + "\", \"name\": \"Thing\", \"amount_cents\": " + amount + ", \"rhythm\": \"" + rhythm + "\", \"next_due\": \"2026-12-01\"}";
    }

    private static String body(String asOf, String currency, int version, String costs) {
        return "{\"contract_version\": %d, \"as_of\": \"%s\", \"currency\": \"%s\", \"fixed_costs\": %s}".formatted(version, asOf, currency, costs);
    }

    private void changesNothingAndShowsStale(String code) {
        assertThat(service.test()).as(code).isEqualTo(BusinessFixedCostsService.Result.FAILED);
        assertThat(service.lastFailure()).isEqualTo(code);
        assertThat(service.costs()).as(code).extracting(BusinessFixedCost::id).containsExactlyInAnyOrder("fc-1", "fc-2");
        assertThat(service.appliedAsOf()).as(code).contains(AS_OF);
        assertThat(service.standing()).as(code).hasValueSatisfying(stale -> {
            assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_FAILED);
            assertThat(stale.detail()).isEqualTo(code);
        });
        assertThat(service.recentFetches(1).getFirst().ok()).isFalse();
    }

    @Test
    void anAnswerOfExactlyTheLimitIsAcceptedAndOneByteMoreIsRefused() {
        source.answerOfSize(BusinessFixedCostsClient.MAX_BODY_BYTES);
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.OK);

        source.answerTooLarge();
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.FAILED);
        assertThat(service.lastFailure()).isEqualTo("too_large");
    }

    @Test
    void aGoodAnswerAfterABadOneClearsTheStaleMark() {
        answer(rent());
        service.test();
        source.answer(500, "");
        service.test();
        assertThat(service.standing()).isPresent();

        answer(rent(), insurance());
        service.test();

        assertThat(service.standing()).isEmpty();
        assertThat(service.costs()).hasSize(2);
    }

    // ----- threads, records and logs

    @Test
    void theDailyRunAndSyncNowStartAFetchOnTheirOwnThread() throws Exception {
        answer(rent());
        service.start(BusinessFixedCostsService.Trigger.SCHEDULED);
        awaitIdle();
        service.start(BusinessFixedCostsService.Trigger.USER);
        awaitIdle();

        assertThat(source.requests()).hasSize(2);
        assertThat(service.recentFetches(10)).extracting(BusinessFixedCostsFetchRow::trigger).containsExactly("user", "scheduled");
    }

    @Test
    void aStartWhileOneIsRunningIsSkipped() throws Exception {
        service = serviceFor(source.url(), Duration.ofSeconds(3), Freshness.Limits.defaults());
        source.hang();

        service.start(BusinessFixedCostsService.Trigger.SCHEDULED);
        service.start(BusinessFixedCostsService.Trigger.USER);
        assertThat(service.test()).isEqualTo(BusinessFixedCostsService.Result.BUSY);
        awaitIdle();

        assertThat(source.requests()).as("one request, the others were skipped").hasSize(1);
        assertThat(service.recentFetches(10)).singleElement().satisfies(row -> assertThat(row.trigger()).isEqualTo("scheduled"));
    }

    @Test
    void theSchedulersDailyRunStartsAFetchEvenWithoutABank() throws Exception {
        answer(rent());
        SyncScheduler scheduler = scheduler(service, null, Duration.ZERO);

        scheduler.runOnce();
        awaitIdle();

        assertThat(source.requests()).hasSize(1);
        assertThat(service.costs()).hasSize(1);
    }

    @Test
    void aSourceThatHangsDelaysNeitherTheBankSyncNorTheDailyRun() throws Exception {
        service = serviceFor(source.url(), Duration.ofSeconds(3), Freshness.Limits.defaults());
        source.hang();
        SyncScheduler scheduler = scheduler(service, null, Duration.ZERO);

        long started = System.nanoTime();
        scheduler.runOnce();
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(took).as("the daily run did not wait for the source").isLessThan(Duration.ofMillis(2500));
        assertThat(service.idle()).as("the fetch is still waiting for the source").isFalse();
        awaitIdle();
        assertThat(service.lastFailure()).isEqualTo("timeout");
    }

    @Test
    void theDailyChecksWaitForThisFetchToBeIdleToo() {
        service = serviceFor(source.url(), Duration.ofSeconds(1), Freshness.Limits.defaults());
        source.hang();
        List<String> events = new ArrayList<>();
        DataProblemNotifier recording = new DataProblemNotifier(null, null, java.time.Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("check, business fixed costs idle: " + service.idle());
            }
        };
        SyncScheduler scheduler = scheduler(service, recording, Duration.ofSeconds(20));

        long started = System.nanoTime();
        scheduler.runOnce();
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(events).containsExactly("check, business fixed costs idle: true");
        assertThat(took).as("it waited for the hanging source to time out").isGreaterThanOrEqualTo(Duration.ofMillis(800));
    }

    private SyncScheduler scheduler(BusinessFixedCostsService business, DataProblemNotifier notifier, Duration waitCap) {
        AfterTaxService afterTax = new AfterTaxService(new finances.outbound.AfterTaxClient(new finances.outbound.AfterTaxToken(h.dataFolder), "",
                Duration.ofSeconds(5)), new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
        return new SyncScheduler(h.sync, afterTax, h.privateExpenses, business, notifier, null, null, h.clock, true, "04:30", waitCap,
                Duration.ofMillis(20));
    }

    @Test
    void thatOldestFetchRecordsAreDroppedBeyondTheHundredKept() {
        answer();
        for (int i = 0; i < BusinessFixedCostsStore.KEEP_FETCHES + 3; i++) {
            service.test();
        }

        assertThat(store.fetchCount()).isEqualTo(BusinessFixedCostsStore.KEEP_FETCHES);
    }

    @Test
    void noUrlTokenIdNameCounterpartyOrAmountReachesTheLogDuringValidInvalidSlowAndFailingFetches() throws Exception {
        writeToken(TOKEN);
        BusinessFixedCostsService quick = serviceFor(source.url(), Duration.ofMillis(600), Freshness.Limits.defaults());
        LogCapture appender = LogCapture.open();
        try (appender) {
            source.answerCosts(AS_OF, FakeBusinessFixedCostsSource.cost("leaky-id-1", "Leaky Name", 987654, "monthly", "2026-12-01", "Leaky Counterparty"));
            quick.test();
            source.answer(500, "{\"error\": \"leaky-secret\"}");
            quick.test();
            source.answer("{\"fixed_costs\": [{\"id\": \"leaky-id-2\", \"amount_cents\": 12.5");
            quick.test();
            source.hang();
            quick.test();
            source.trickle();
            quick.test();
            source.answerCosts(AS_OF, FakeBusinessFixedCostsSource.cost("leaky-id-3", "Leaky Name", 111, "monthly", "2026-12-01"),
                    FakeBusinessFixedCostsSource.cost("leaky-id-3", "Leaky Name", 111, "monthly", "2026-12-01"));
            quick.test();
            h.jdbc.sql("drop table business_fixed_costs_fetch").update();
            source.answerCosts(Instant.parse("2026-11-26T09:00:00Z"),
                    FakeBusinessFixedCostsSource.cost("leaky-id-1", "Leaky Name", 987654, "monthly", "2026-12-01", "Leaky Counterparty"));
            quick.test();
        }

        List<String> logged = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (event.getLoggerName().startsWith("com.sun.net.httpserver")) {
                continue; // the fake source's own server logging, not this application's
            }
            logged.add(event.getFormattedMessage());
            for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
                logged.add(proxy.getMessage());
            }
        }
        String all = String.join("\n", logged);
        assertThat(all).contains("Business-fixed-costs fetch");
        assertThat(all).doesNotContain(TOKEN).doesNotContain(source.url()).doesNotContain("127.0.0.1").doesNotContain(FakeBusinessFixedCostsSource.PATH)
                .doesNotContain("business-fixed-costs.json").doesNotContain("leaky").doesNotContain("Leaky").doesNotContain("987654")
                .doesNotContain("9876.54");
    }
}
