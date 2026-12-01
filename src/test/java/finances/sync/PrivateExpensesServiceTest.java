package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.categories.CategoryService;
import finances.money.Freshness;
import finances.outbound.PrivateExpensesClient;
import finances.outbound.PrivateExpensesToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * The private-expenses source (issue #117) against a fake source on this machine that serves valid, invalid, slow and failing answers:
 * what is requested, what is stored, what is kept when something goes wrong, the guard against a wrong answer, and that a slow source
 * never delays anything else. Fictional data only.
 */
class PrivateExpensesServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-11-26T06:00:00Z");
    private static final String TOKEN = "fictional-token-0123456789";
    /** What the daily fetch asks from at NOW: 90 days back. */
    private static final String DAILY_FROM = "2026-08-28";
    /** What the first fetch and "Fetch everything" ask from at NOW: the start of last year. */
    private static final String FULL_FROM = "2025-01-01";

    @TempDir
    Path folder;

    BankHarness h;
    FakePrivateExpensesSource source;
    PrivateExpensesStore store;
    PrivateExpensesService service;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakePrivateExpensesSource();
        store = new PrivateExpensesStore(h.jdbc);
        service = serviceFor(source.url(), Duration.ofSeconds(5));
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private PrivateExpensesService serviceFor(String url, Duration timeout) {
        PrivateExpensesClient client = new PrivateExpensesClient(new PrivateExpensesToken(h.dataFolder), url, timeout);
        return new PrivateExpensesService(client, store, h.accounts, h.transactions, h.categories, h.income, h.transfers, Freshness.Limits.defaults(), h.clock, h.manager);
    }

    private void writeToken(String content) throws IOException {
        Path secrets = h.folder.resolve("secrets");
        Files.createDirectories(secrets);
        Files.writeString(secrets.resolve("private-expenses-token"), content);
    }

    private void awaitIdle() throws InterruptedException {
        for (int i = 0; i < 300 && !service.idle(); i++) {
            Thread.sleep(50);
        }
        assertThat(service.idle()).isTrue();
    }

    private static String expense(String id, String day, long cents, String counterparty) {
        return FakePrivateExpensesSource.expense(id, day, cents, counterparty, "Things");
    }

    private void answer(String... expenses) {
        source.answerExpenses(AS_OF, expenses);
    }

    private List<Transaction> stored() {
        return h.accounts.bookkeepingAccount().map(a -> h.transactions.forAccount(a.id(), 0).items()).orElse(List.of());
    }

    private Transaction stored(String reference) {
        return stored().stream().filter(t -> reference.equals(t.reference())).findFirst().orElseThrow();
    }

    private long rows() {
        return h.jdbc.sql("select count(*) from transactions").query(Long.class).single();
    }

    // ----- the request

    @Test
    void theRequestIsAGetWithFromTheStartOfLastYearTheFirstTimeAndNinetyDaysBackAfterThat() {
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);
        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);

        assertThat(source.requests()).hasSize(2);
        FakePrivateExpensesSource.Request first = source.requests().getFirst();
        assertThat(first.method()).isEqualTo("GET");
        assertThat(first.path()).isEqualTo(FakePrivateExpensesSource.PATH);
        assertThat(first.query()).isEqualTo("from=" + FULL_FROM);
        assertThat(first.body()).isEmpty();
        assertThat(first.header("Accept")).isEqualTo("application/json");
        assertThat(first.header("Authorization")).isNull();
        assertThat(source.requests().get(1).query()).isEqualTo("from=" + DAILY_FROM);
    }

    @Test
    void theDailyWindowIsCountedInTheClocksZoneAndFetchEverythingAsksFromLastYearAgain() {
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"));
        service.test();

        assertThat(service.fetchEverything()).isEqualTo(PrivateExpensesService.Result.OK);

        assertThat(source.requests().get(1).query()).isEqualTo("from=" + FULL_FROM);
        assertThat(service.recentFetches(10)).extracting(PrivateExpensesFetchRow::trigger).containsExactly("full", "test");
    }

    @Test
    void aFirstFetchThatFailedIsStillAFirstFetch() {
        source.answer(500, "");
        service.test();
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"));

        service.test();

        assertThat(source.requests()).extracting(FakePrivateExpensesSource.Request::query).containsExactly("from=" + FULL_FROM, "from=" + FULL_FROM);
    }

    @Test
    void aTokenFileIsSentAsABearerTokenStrippedAndNoTokenSendsNoAuthorization() throws Exception {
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

            assertThat(service.test()).as(token).isEqualTo(PrivateExpensesService.Result.FAILED);

            assertThat(service.lastFailure()).isEqualTo("token_unreadable");
        }
        assertThat(source.requests()).as("nothing was sent").isEmpty();
        assertThat(h.accounts.bookkeepingAccount()).isEmpty();
    }

    @Test
    void withoutAConfiguredSourceNothingIsRequestedStoredOrFailing() {
        PrivateExpensesService none = serviceFor("", Duration.ofSeconds(5));

        none.start(PrivateExpensesService.Trigger.SCHEDULED);
        none.start(PrivateExpensesService.Trigger.USER);

        assertThat(none.configured()).isFalse();
        assertThat(none.test()).isEqualTo(PrivateExpensesService.Result.NOT_CONFIGURED);
        assertThat(none.fetchEverything()).isEqualTo(PrivateExpensesService.Result.NOT_CONFIGURED);
        assertThat(none.confirm()).isEqualTo(PrivateExpensesService.Result.NOT_CONFIGURED);
        assertThat(none.recentFetches(10)).isEmpty();
        assertThat(none.standing()).isEmpty();
        assertThat(none.lastFailure()).isNull();
        assertThat(none.hasStored()).isFalse();
        assertThat(source.requests()).isEmpty();
        assertThat(h.accounts.bookkeepingAccount()).isEmpty();
    }

    // ----- storing

    @Test
    void aValidAnswerIsStoredAsBookedTransactionsOfTheBookkeepingAccountInThePrivateScope() {
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"), expense("exp-2", "2026-09-04", -500, "Corner Grocery"));

        service.test();

        Account account = h.accounts.bookkeepingAccount().orElseThrow();
        assertThat(account.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(account.source()).isEqualTo(Source.BOOKKEEPING);
        assertThat(stored("exp-1").amount().cents()).isEqualTo(-1234);
        assertThat(stored("exp-2").amount().cents()).isEqualTo(500);
        assertThat(stored("exp-1").counterpartyName()).isEqualTo("Corner Grocery");
        assertThat(stored("exp-1").description()).isEqualTo("Things");
        assertThat(service.recentFetches(1).getFirst()).satisfies(row -> {
            assertThat(row.outcome()).isEqualTo("ok");
            assertThat(row.added()).isEqualTo(2);
            assertThat(row.asOf()).isEqualTo(AS_OF);
            assertThat(row.requestedFrom().toString()).isEqualTo(FULL_FROM);
        });
        assertThat(service.appliedAsOf()).contains(AS_OF);
        assertThat(service.hasStored()).isTrue();
    }

    @Test
    void theSameAnswerTwiceAddsNothingAndUpdatesNothing() {
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"), expense("exp-2", "2026-09-04", 500, "Example Gym"));
        service.test();

        service.test();

        PrivateExpensesFetchRow second = service.recentFetches(1).getFirst();
        assertThat(second.added()).isZero();
        assertThat(second.updated()).isZero();
        assertThat(second.removed()).isZero();
        assertThat(rows()).isEqualTo(2);
    }

    @Test
    void aChangedExpenseIsUpdatedAndKeepsWhatTheOwnerEntered() {
        answer(expense("exp-1", "2026-09-03", 1234, "Corner Grocery"));
        service.test();
        h.transactions.setNote(stored("exp-1").id(), "for the party");
        answer(expense("exp-1", "2026-09-03", 1500, "Corner Grocery"));

        service.test();

        assertThat(service.recentFetches(1).getFirst().updated()).isEqualTo(1);
        assertThat(stored("exp-1").amount().cents()).isEqualTo(-1500);
        assertThat(stored("exp-1").note()).isEqualTo("for the party");
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void aMissingExpenseIsMarkedRemovedAndComesBackRestoredWhileTheCountsAreRecorded() {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        service.test();
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        service.test();

        assertThat(service.recentFetches(1).getFirst().removed()).isEqualTo(1);
        assertThat(stored("exp-2").noLongerReported()).isTrue();

        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        service.test();

        assertThat(service.recentFetches(1).getFirst().restored()).isEqualTo(1);
        assertThat(stored("exp-2").noLongerReported()).isFalse();
    }

    @Test
    void anExpenseBeforeTheDailyWindowAndMissingFromTheAnswerIsNotMarkedRemoved() {
        answer(expense("old-1", "2026-03-10", 1000, "Corner Grocery"), expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        service.test();
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));

        service.test();

        assertThat(source.requests().get(1).query()).isEqualTo("from=" + DAILY_FROM);
        assertThat(service.recentFetches(1).getFirst().removed()).isZero();
        assertThat(stored("old-1").noLongerReported()).isFalse();
    }

    // ----- the guard

    @Test
    void anEmptyAnswerWhileExpensesAreStoredIsHeldBackAndShownStaleUntilConfirmed() {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"),
                expense("exp-3", "2026-09-05", 3000, "Corner Grocery"));
        service.test();
        h.clock.set(NOW.plusSeconds(3600));
        answer();

        assertThat(service.test()).as("the source answered, but its answer was not applied").isEqualTo(PrivateExpensesService.Result.FAILED);

        assertThat(stored()).hasSize(3).noneMatch(Transaction::noLongerReported);
        PrivateExpensesFetchRow held = service.recentFetches(1).getFirst();
        assertThat(held.outcome()).isEqualTo("guarded");
        assertThat(held.reason()).isEqualTo("would_remove");
        assertThat(held.wouldRemove()).isEqualTo(3);
        assertThat(service.wouldRemove()).contains(3);
        assertThat(service.standing()).hasValueSatisfying(stale -> {
            assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_FAILED);
            assertThat(stale.detail()).isEqualTo("would_remove");
        });
        assertThat(service.appliedAsOf()).as("what was applied is still the first answer").contains(AS_OF);

        assertThat(service.confirm()).isEqualTo(PrivateExpensesService.Result.OK);

        assertThat(source.requests().getLast().query()).as("the confirmation asks with the window of the held fetch").isEqualTo("from=" + DAILY_FROM);
        assertThat(stored()).hasSize(3).allMatch(Transaction::noLongerReported);
        assertThat(service.recentFetches(1).getFirst().removed()).isEqualTo(3);
        assertThat(service.wouldRemove()).isEmpty();
        assertThat(service.standing()).isEmpty();
    }

    @Test
    void aLaterAnswerThatRemovesLittleIsAppliedAsUsualAndConfirmingWithNothingHeldIsANoOp() {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        service.test();
        answer();
        service.test();
        assertThat(service.wouldRemove()).contains(2);

        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        service.test();

        assertThat(service.recentFetches(1).getFirst().outcome()).isEqualTo("ok");
        assertThat(service.wouldRemove()).isEmpty();
        int requests = source.requests().size();
        assertThat(service.confirm()).isEqualTo(PrivateExpensesService.Result.NOTHING_TO_CONFIRM);
        assertThat(source.requests()).hasSize(requests);
    }

    // ----- age

    @Test
    void anAnswerOlderThanTheStoredOneChangesNothingIsRecordedAsGoodWithANoteAndIsNotStale() {
        source.answerExpenses(Instant.parse("2026-11-26T08:00:00Z"), expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        service.test();
        source.answerExpenses(Instant.parse("2026-11-26T07:00:00Z"), expense("exp-1", "2026-09-03", 9999, "Corner Grocery"),
                expense("exp-9", "2026-09-09", 5, "Example Gym"));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);

        PrivateExpensesFetchRow row = service.recentFetches(1).getFirst();
        assertThat(row.ok()).isTrue();
        assertThat(row.olderNote()).isTrue();
        assertThat(row.added()).isZero();
        assertThat(stored()).hasSize(1);
        assertThat(stored("exp-1").amount().cents()).isEqualTo(-1000);
        assertThat(service.appliedAsOf()).contains(Instant.parse("2026-11-26T08:00:00Z"));
        assertThat(service.lastFailure()).isNull();
        assertThat(service.standing()).isEmpty();
    }

    @Test
    void anAsOfFiveMinutesAheadIsAcceptedWithAgeZeroAndOneSecondMoreIsRefused() {
        source.answerExpenses(NOW.plusSeconds(300), expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);
        assertThat(service.standing()).isEmpty();

        source.answerExpenses(NOW.plusSeconds(301), expense("exp-1", "2026-09-03", 7, "Corner Grocery"));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.FAILED);
        assertThat(service.lastFailure()).isEqualTo("as_of_in_future");
        assertThat(stored("exp-1").amount().cents()).isEqualTo(-1000);
    }

    @Test
    void whatIsStoredIsFreshAtExactlyFortyEightHoursAndStaleOneSecondLater() {
        source.answerExpenses(NOW.minus(Duration.ofHours(48)), expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        service.test();

        assertThat(service.standing()).as("exactly 48 hours").isEmpty();

        h.clock.set(NOW.plusSeconds(1));

        assertThat(service.standing()).hasValueSatisfying(stale -> assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_OLD));
    }

    @Test
    void theLimitComesFromItsOwnSetting() {
        source.answerExpenses(NOW.minus(Duration.ofHours(10)), expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        PrivateExpensesClient client = new PrivateExpensesClient(new PrivateExpensesToken(h.dataFolder), source.url(), Duration.ofSeconds(5));
        PrivateExpensesService strict = new PrivateExpensesService(client, store, h.accounts, h.transactions, h.categories,
                h.income, h.transfers, new Freshness.Limits(36, 14, 45, 100, 100, 48, 9), h.clock, h.manager);

        strict.test();

        assertThat(strict.standing()).hasValueSatisfying(stale -> assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_OLD));
        assertThat(service.standing()).isEmpty();
    }

    // ----- what the owner entered and the rules

    @Test
    void aRuleOnTheCounterpartyCategorisesANewExpenseAndTheHintAloneDoesNot() {
        long fitness = h.categories.add("Fitness", Scope.PRIVATE).id();
        h.categories.addRule(new CategoryService.RuleInput("Example Gym", null, null, null, null, null, fitness));
        answer(expense("exp-1", "2026-09-03", 1000, "Example Gym"), expense("exp-2", "2026-09-04", 2000, "Corner Grocery"));

        service.test();

        assertThat(h.categories.assignment(stored("exp-1").id()).categoryId()).isEqualTo(fitness);
        assertThat(h.categories.assignment(stored("exp-2").id()).has()).as("a hint is not a category").isFalse();
        assertThat(h.transactions.raw(stored("exp-2").id())).contains("hint-exp-2");
        assertThat(h.transactions.reviewInbox(0).items()).extracting(Transaction::reference).containsExactly("exp-2");
    }

    // ----- invalid answers

    private void changesNothingAndShowsStale(String code) {
        List<String> before = h.jdbc.sql("select reference || ':' || amount_cents || ':' || coalesce(no_longer_reported_at, '') from transactions order by id")
                .query(String.class).list();
        long fetches = service.recentFetches(100).size();

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.FAILED);

        assertThat(h.jdbc.sql("select reference || ':' || amount_cents || ':' || coalesce(no_longer_reported_at, '') from transactions order by id")
                .query(String.class).list()).as(code).isEqualTo(before);
        assertThat(service.recentFetches(100)).hasSize((int) fetches + 1);
        assertThat(service.recentFetches(1).getFirst().outcome()).isEqualTo("failed");
        assertThat(service.lastFailure()).as(code).isEqualTo(code);
        assertThat(service.standing()).as(code).hasValueSatisfying(stale -> {
            assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_FAILED);
            assertThat(stale.detail()).isEqualTo(code);
        });
        assertThat(service.appliedAsOf()).contains(AS_OF);
    }

    private void storedFirst() {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);
    }

    private String answerWith(String asOf, String currency, int version, String from, String expenses) {
        return "{\"contract_version\": %d, \"as_of\": \"%s\", \"currency\": \"%s\", \"from\": \"%s\", \"expenses\": %s}".formatted(version, asOf,
                currency, from, expenses);
    }

    @Test
    void everyKindOfInvalidAnswerChangesNothingAndShowsStaleWithItsReason() throws Exception {
        storedFirst();
        PrivateExpensesService quick = serviceFor(source.url(), Duration.ofMillis(700));
        String good = "[" + expense("exp-1", "2026-09-03", 1000, "Corner Grocery") + "]";
        String asOf = "2026-11-26T09:00:00Z";
        String from = DAILY_FROM;
        String ok = "{\"id\": \"n\", \"booking_date\": \"2026-09-10\", \"amount_cents\": 5}";
        record Case(String code, String body, int status) {
        }
        List<Case> cases = List.of(
                new Case("status", "{}", 500),
                new Case("not_json", "this is not json", 200),
                new Case("not_json", "{\"contract_version\": 1, \"contract_version\": 1}", 200),
                new Case("missing_field", "{\"contract_version\": 1, \"currency\": \"EUR\", \"expenses\": []}", 200),
                new Case("missing_field", "{\"contract_version\": 1, \"as_of\": \"" + asOf + "\", \"expenses\": []}", 200),
                new Case("missing_field", "{\"contract_version\": 1, \"as_of\": \"" + asOf + "\", \"currency\": \"EUR\"}", 200),
                new Case("not_an_integer", answerWith(asOf, "EUR", 1, from, "[{\"id\": \"n\", \"booking_date\": \"2026-09-10\", \"amount_cents\": 12.34}]"), 200),
                new Case("not_an_integer", answerWith(asOf, "EUR", 1, from, "[{\"id\": \"n\", \"booking_date\": \"2026-09-10\", \"amount_cents\": \"1234\"}]"), 200),
                new Case("not_an_integer", answerWith(asOf, "EUR", 1, from, "[{\"id\": \"n\", \"booking_date\": \"2026-09-10\", \"amount_cents\": 9007199254740992}]"), 200),
                new Case("currency", answerWith(asOf, "USD", 1, from, good), 200),
                new Case("version", answerWith(asOf, "EUR", 2, from, good), 200),
                new Case("from_mismatch", answerWith(asOf, "EUR", 1, "2026-01-01", good), 200),
                new Case("duplicate_id", answerWith(asOf, "EUR", 1, from, "[" + ok + "," + ok + "]"), 200),
                new Case("id_too_long", answerWith(asOf, "EUR", 1, from,
                        "[{\"id\": \"" + "x".repeat(101) + "\", \"booking_date\": \"2026-09-10\", \"amount_cents\": 5}]"), 200),
                new Case("before_from", answerWith(asOf, "EUR", 1, from, "[{\"id\": \"n\", \"booking_date\": \"2026-08-27\", \"amount_cents\": 5}]"), 200),
                new Case("as_of_in_future", answerWith("2026-11-26T12:05:01Z", "EUR", 1, from, good), 200));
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
        assertThat(rows()).isEqualTo(2);
    }

    @Test
    void anIdOfOneHundredCharactersIsAccepted() {
        answer(FakePrivateExpensesSource.expense("x".repeat(100), "2026-09-03", 5, "Corner Grocery", "Things"));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);

        assertThat(stored()).hasSize(1);
    }

    @Test
    void aGoodAnswerAfterABadOneClearsTheStaleMark() {
        storedFirst();
        source.answer(500, "");
        service.test();
        assertThat(service.standing()).isPresent();

        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"), expense("exp-2", "2026-09-04", 2000, "Example Gym"));
        service.test();

        assertThat(service.standing()).isEmpty();
    }

    @Test
    void aFailureBeforeAnythingWasStoredCreatesNoAccountAndShowsNothingStale() {
        source.answer(500, "");

        service.test();

        assertThat(h.accounts.bookkeepingAccount()).isEmpty();
        assertThat(service.lastFailure()).isEqualTo("status");
        assertThat(service.standing()).as("there is no figure to be stale yet").isEmpty();
    }

    // ----- threads, records and logs

    @Test
    void theDailyRunAndSyncNowStartAFetchOnTheirOwnThread() throws Exception {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        service.start(PrivateExpensesService.Trigger.SCHEDULED);
        awaitIdle();
        service.start(PrivateExpensesService.Trigger.USER);
        awaitIdle();

        assertThat(source.requests()).hasSize(2);
        assertThat(service.recentFetches(10)).extracting(PrivateExpensesFetchRow::trigger).containsExactly("user", "scheduled");
    }

    @Test
    void theSchedulersDailyRunStartsAFetchEvenWithoutABank() throws Exception {
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));
        SyncScheduler scheduler = new SyncScheduler(h.sync, new AfterTaxService(new finances.outbound.AfterTaxClient(
                new finances.outbound.AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5)), new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(),
                h.clock, h.manager), service, h.clock, true, "04:30");

        scheduler.runOnce();
        awaitIdle();

        assertThat(source.requests()).hasSize(1);
        assertThat(stored()).hasSize(1);
    }

    @Test
    void aSourceThatHangsDelaysNeitherTheBankSyncNorTheDailyRun() throws Exception {
        service = serviceFor(source.url(), Duration.ofSeconds(3));
        source.hang();
        SyncScheduler scheduler = new SyncScheduler(h.sync, new AfterTaxService(new finances.outbound.AfterTaxClient(
                new finances.outbound.AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5)), new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(),
                h.clock, h.manager), service, h.clock, true, "04:30");

        long started = System.nanoTime();
        scheduler.runOnce();
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(took).as("the daily run did not wait for the source").isLessThan(Duration.ofMillis(2500));
        assertThat(service.idle()).as("the fetch is still waiting for the source").isFalse();
        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.BUSY);
        awaitIdle();
        assertThat(service.lastFailure()).isEqualTo("timeout");
    }

    @Test
    void thatOldestFetchRecordsAreDroppedBeyondTheHundredKept() {
        answer();
        for (int i = 0; i < PrivateExpensesStore.KEEP_FETCHES + 3; i++) {
            service.test();
        }

        assertThat(store.fetchCount()).isEqualTo(PrivateExpensesStore.KEEP_FETCHES);
    }

    @Test
    void noUrlTokenIdCounterpartyOrAmountReachesTheLogDuringValidInvalidSlowAndFailingFetches() throws Exception {
        writeToken(TOKEN);
        PrivateExpensesService quick = serviceFor(source.url(), Duration.ofMillis(600));
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.setLevel(Level.DEBUG);
        root.addAppender(appender);
        try {
            source.answerExpenses(AS_OF, expense("leaky-id-1", "2026-09-03", 987654, "Leaky Counterparty"));
            quick.test();
            source.answer(500, "{\"error\": \"leaky-secret\"}");
            quick.test();
            source.answer("{\"expenses\": [{\"id\": \"leaky-id-2\", \"amount_cents\": 12.5");
            quick.test();
            source.hang();
            quick.test();
            source.trickle();
            quick.test();
            source.answerExpenses(AS_OF, expense("leaky-id-3", "2026-09-03", 111, "Leaky Counterparty"),
                    expense("leaky-id-3", "2026-09-03", 111, "Leaky Counterparty"));
            quick.test();
            source.answerExpenses(Instant.parse("2026-11-26T08:00:00Z"));
            quick.test(); // held back: would remove the one stored
            h.jdbc.sql("drop table private_expenses_fetch").update();
            source.answerExpenses(Instant.parse("2026-11-26T09:00:00Z"), expense("leaky-id-1", "2026-09-03", 987654, "Leaky Counterparty"));
            quick.test();
        } finally {
            root.detachAppender(appender);
            root.setLevel(before);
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
        assertThat(all).contains("Private-expenses fetch");
        assertThat(all).doesNotContain(TOKEN).doesNotContain(source.url()).doesNotContain("127.0.0.1").doesNotContain(FakePrivateExpensesSource.PATH)
                .doesNotContain("private-expenses.json").doesNotContain("leaky").doesNotContain("Leaky").doesNotContain("987654").doesNotContain("9876.54")
                .doesNotContain("Corner Grocery");
    }

    @Test
    void anAccountOfAnotherKindIsNeverTouched() {
        Account everyday = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        answer(expense("exp-1", "2026-09-03", 1000, "Corner Grocery"));

        service.test();

        assertThat(h.transactions.forAccount(everyday.id(), 0).items()).isEmpty();
        assertThat(h.accounts.list(false)).extracting(s -> s.account().id()).containsExactly(everyday.id());
    }
    // ----- money between own accounts, and income from the business (issue #296)

    private static final String EVERYDAY_IBAN = "NL51XMPL0000000001";
    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";
    private static final String BUSINESS_IBAN = "NL94XMPL0000000003";
    private static final String SHOP_IBAN = "NL10SHOP0000000101";
    private static final java.time.YearMonth NOVEMBER = java.time.YearMonth.of(2026, 11);

    private static String expenseTo(String id, String day, long cents, String iban) {
        return FakePrivateExpensesSource.expense(id, day, cents, "Corner Grocery", iban, "Things");
    }

    private boolean isTransfer(String reference) {
        return h.jdbc.sql("select is_transfer from transactions where reference = ?").param(reference).query(Integer.class).single() == 1;
    }

    private Long transferWith(String reference) {
        return h.jdbc.sql("select transfer_with from transactions where reference = ?").param(reference).query((rs, n) -> {
            long value = rs.getLong(1);
            return rs.wasNull() ? null : value;
        }).list().getFirst();
    }

    private long spentIn(java.time.YearMonth month) {
        return new finances.categories.SpendingService(h.jdbc, h.income).spent(month).values().stream().mapToLong(Long::longValue).sum();
    }

    private long paidByTheBusinessIn(java.time.YearMonth month) {
        return h.income.month(month).sources().stream().filter(s -> s.source().builtIn()).mapToLong(s -> s.received().cents()).sum();
    }

    private long categoryId(String name) {
        return h.categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    @Test
    void aCompanyCardPurchaseARefundAndTwoMovesToOwnIbansAreSortedOutAsTheContractSays() {
        h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, EVERYDAY_IBAN);
        h.ownIbans.add(SAVINGS_IBAN, "Rainy day", Scope.PRIVATE);
        answer(expenseTo("purchase", "2026-11-10", 1234, SHOP_IBAN), expenseTo("refund", "2026-11-12", -200, SHOP_IBAN),
                expenseTo("to-everyday", "2026-11-14", 10000, EVERYDAY_IBAN), expenseTo("to-listed", "2026-11-15", 5000, SAVINGS_IBAN));

        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);

        assertThat(isTransfer("to-everyday")).isTrue();
        assertThat(isTransfer("to-listed")).isTrue();
        assertThat(transferWith("to-everyday")).isNull();
        assertThat(transferWith("to-listed")).isNull();
        assertThat(isTransfer("purchase")).isFalse();
        assertThat(isTransfer("refund")).isFalse();
        assertThat(spentIn(NOVEMBER)).isEqualTo(1034);
        assertThat(paidByTheBusinessIn(NOVEMBER)).isEqualTo(1034);
    }

    @Test
    void theRefundAloneLowersBothSpendingAndWhatTheBusinessPaid() {
        answer(expenseTo("refund", "2026-11-12", -200, SHOP_IBAN));

        service.test();

        assertThat(spentIn(NOVEMBER)).isEqualTo(-200);
        assertThat(paidByTheBusinessIn(NOVEMBER)).isEqualTo(-200);
    }

    @Test
    void theBuiltInSourceIsCreatedWithTheFirstExpenseOnceAndNotWithoutOne() {
        answer();
        service.test();
        assertThat(h.income.sources()).as("an answer with no expense stores nothing").isEmpty();

        answer(expenseTo("purchase", "2026-11-10", 1234, SHOP_IBAN));
        service.test();
        service.test();

        assertThat(h.income.sources()).singleElement().satisfies(source -> {
            assertThat(source.builtIn()).isTrue();
            assertThat(source.name()).isEqualTo(finances.accounts.IncomeService.BUSINESS_PAID_NAME);
            assertThat(source.isRepeating()).isFalse();
        });
    }

    @Test
    void theCounterpartyIbanIsStoredCompactAndAnAnswerWithoutOneStoresNone() {
        answer(FakePrivateExpensesSource.expense("spaced", "2026-11-10", 1000, "Corner Grocery", "nl10 shop 0000 0001 01", "Things"),
                expense("plain", "2026-11-11", 500, "Corner Grocery"));

        service.test();

        assertThat(stored("spaced").counterpartyIban()).isEqualTo(SHOP_IBAN);
        assertThat(stored("plain").counterpartyIban()).isNull();
    }

    @Test
    void anExpenseThatComesAgainWithAChangedIbanIsUpdatedInPlaceAndKeepsWhatTheOwnerEntered() {
        long groceries = categoryId("Groceries");
        answer(expense("exp-1", "2026-11-10", 1000, "Corner Grocery"));
        service.test();
        long id = stored("exp-1").id();
        h.categories.setHand(id, groceries);
        h.transactions.setNote(id, "for the party");

        answer(expenseTo("exp-1", "2026-11-10", 1000, SHOP_IBAN));
        service.test();

        assertThat(rows()).isEqualTo(1);
        assertThat(stored("exp-1").id()).isEqualTo(id);
        assertThat(stored("exp-1").counterpartyIban()).isEqualTo(SHOP_IBAN);
        assertThat(stored("exp-1").note()).isEqualTo("for the party");
        assertThat(h.jdbc.sql("select category_id from transaction_category where transaction_id = ?").param(id).query(Long.class).single())
                .isEqualTo(groceries);
    }

    @Test
    void anIncomingBankRowOfTheSameAmountIsNeverPairedWithAnExpenseToAnOwnAccount() {
        Account everyday = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, EVERYDAY_IBAN);
        h.transactions.deliver(everyday.id(), Source.CSV, List.of(new finances.accounts.DeliveredTransaction(java.time.LocalDate.parse("2026-11-14"), null,
                10000, "EUR", "Example Client BV", null, "Fictional payment", finances.accounts.TransactionStatus.BOOKED, "bank-1", "raw")));
        long bankRow = h.jdbc.sql("select id from transactions where reference = 'bank-1'").query(Long.class).single();
        answer(expenseTo("to-everyday", "2026-11-14", 10000, EVERYDAY_IBAN));

        service.test();

        assertThat(isTransfer("to-everyday")).isTrue();
        assertThat(h.jdbc.sql("select is_transfer from transactions where id = ?").param(bankRow).query(Integer.class).single()).isZero();
        assertThat(h.income.month(NOVEMBER).other()).extracting(finances.accounts.IncomeMonth.Received::transactionId).containsExactly(bankRow);
        assertThat(h.transfers.candidates(bankRow)).isEmpty();
        assertThat(h.transfers.candidates(stored("to-everyday").id())).isEmpty();
        assertThat(h.transfers.proposals()).isEmpty();
    }

    @Test
    void takingAnOwnIbanOffTheListTurnsTheExpenseIntoSpendingAndIncomeAndAddingItBackReversesThatKeepingTheCategory() {
        long groceries = categoryId("Groceries");
        h.ownIbans.add(SAVINGS_IBAN, "Rainy day", Scope.PRIVATE);
        answer(expenseTo("to-listed", "2026-11-15", 5000, SAVINGS_IBAN));
        service.test();
        assertThat(isTransfer("to-listed")).isTrue();
        assertThat(spentIn(NOVEMBER)).isZero();
        assertThat(paidByTheBusinessIn(NOVEMBER)).isZero();
        long id = stored("to-listed").id();
        long entry = h.ownIbans.list().getFirst().id();
        // A category set by hand before it was a transfer: written directly, as setHand refuses a transfer.
        h.jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-11-16T10:00:00Z')").params(id, groceries)
                .update();

        h.ownIbans.remove(entry);

        assertThat(isTransfer("to-listed")).isFalse();
        assertThat(spentIn(NOVEMBER)).isEqualTo(5000);
        assertThat(paidByTheBusinessIn(NOVEMBER)).isEqualTo(5000);
        assertThat(new finances.categories.SpendingService(h.jdbc, h.income).spent(NOVEMBER)).containsEntry(groceries, 5000L);

        h.ownIbans.add(SAVINGS_IBAN, "Rainy day", Scope.PRIVATE);

        assertThat(isTransfer("to-listed")).isTrue();
        assertThat(spentIn(NOVEMBER)).isZero();
        assertThat(paidByTheBusinessIn(NOVEMBER)).isZero();
        assertThat(h.jdbc.sql("select category_id from transaction_category where transaction_id = ?").param(id).query(Long.class).single())
                .isEqualTo(groceries);
    }

    @Test
    void anAccountWithTheIbanTurnsTheExpenseIntoATransferAndKeepsTheCategoryWhenItIsGone() {
        long groceries = categoryId("Groceries");
        answer(expenseTo("to-savings", "2026-11-15", 5000, SAVINGS_IBAN));
        service.test();
        long id = stored("to-savings").id();
        h.categories.setHand(id, groceries);
        assertThat(spentIn(NOVEMBER)).isEqualTo(5000);

        h.accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        h.transfers.recogniseAfterChange();

        assertThat(isTransfer("to-savings")).isTrue();
        assertThat(spentIn(NOVEMBER)).isZero();
        assertThat(paidByTheBusinessIn(NOVEMBER)).isZero();
        assertThat(h.jdbc.sql("select count(*) from transaction_category where transaction_id = ?").param(id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anExpenseToOrARefundFromAnOwnBusinessIbanIsATransferToo() {
        h.accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, BUSINESS_IBAN);
        answer(expenseTo("to-business", "2026-11-15", 5000, BUSINESS_IBAN), expenseTo("from-business", "2026-11-16", -700, BUSINESS_IBAN),
                expense("no-iban", "2026-11-17", 300, "Corner Grocery"));

        service.test();

        assertThat(isTransfer("to-business")).isTrue();
        assertThat(isTransfer("from-business")).isTrue();
        assertThat(isTransfer("no-iban")).isFalse();
        assertThat(spentIn(NOVEMBER)).isEqualTo(300);
        assertThat(paidByTheBusinessIn(NOVEMBER)).isEqualTo(300);
    }
}
