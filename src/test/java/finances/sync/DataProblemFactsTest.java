package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The facts of the data-problem notifications (issue #319) as the stores give them: which consents and bank accounts count, the runs after the
 * newest success, and what a fetch of each source counts as. Fictional data only.
 */
class DataProblemFactsTest {

    private static final Map<String, String> USER = Map.of("Psu-Ip-Address", "192.0.2.10", "Psu-User-Agent", "Fictional Browser");

    @TempDir
    Path folder;

    BankHarness h;
    FreshnessService freshness;
    AfterTaxStore afterTaxStore;
    PrivateExpensesStore privateStore;
    BusinessFixedCostsStore businessStore;
    DataProblemFacts facts;
    long consent;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        afterTaxStore = new AfterTaxStore(h.jdbc);
        AfterTaxService afterTax = new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5)), afterTaxStore,
                Freshness.Limits.defaults(), h.clock, h.manager);
        privateStore = new PrivateExpensesStore(h.jdbc);
        businessStore = new BusinessFixedCostsStore(h.jdbc);
        BusinessFixedCostsService business = h.own(new BusinessFixedCostsService(
                new finances.outbound.BusinessFixedCostsClient(new finances.outbound.BusinessFixedCostsToken(h.dataFolder), "", Duration.ofSeconds(5)),
                businessStore, Freshness.Limits.defaults(), h.clock, h.manager));
        facts = new DataProblemFacts(freshness, h.status, h.accounts, afterTax, h.privateExpenses, business, h.clock);
        LinkOutcome outcome = h.linkBank(USER);
        consent = outcome.consentId();
        List<BankAccountLink> links = h.store.links(consent);
        h.link.create(consent, links.get(0).id(), "Everyday", Scope.PRIVATE, Kind.CURRENT, USER);
        h.link.create(consent, links.get(1).id(), "Savings", Scope.PRIVATE, Kind.SAVINGS, USER);
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private long everyday() {
        return h.accountIdByIban("NL51XMPL0000000001");
    }

    private long savings() {
        return h.accountIdByIban("NL24XMPL0000000002");
    }

    private Instant validUntil() {
        return h.status.consent(consent).orElseThrow().validUntil();
    }

    private void run(long accountId, String at, boolean ok) {
        Instant started = Instant.parse(at);
        h.store.insertRun(accountId, started, started.plusSeconds(5), SyncTrigger.SCHEDULED, false, ok, ok ? null : "rate_limited", 0, 0, 0, 0, 0, 0);
    }

    // ----- consents

    @Test
    void aConsentEndingWithinSevenDaysCountsWithTheNamesOfItsAccountsAndOneEndingLaterDoesNot() {
        h.clock.set(validUntil().minus(Duration.ofDays(7)).minusSeconds(1));
        assertThat(facts.expiringConsents(7)).as("a little more than seven days").isEmpty();

        h.clock.set(validUntil().minus(Duration.ofDays(7)));
        List<DataProblemNotifier.ConsentFact> found = facts.expiringConsents(7);

        assertThat(found).hasSize(1);
        assertThat(found.getFirst().consentId()).isEqualTo(consent);
        assertThat(found.getFirst().accountNames()).containsExactlyInAnyOrder("Everyday", "Savings");
        assertThat(found.getFirst().endsOn()).isEqualTo(LocalDate.ofInstant(validUntil(), h.clock.getZone()));
        assertThat(found.getFirst().daysLeft()).isEqualTo(7);
        assertThat(freshness.expiringConsents()).as("the overview keeps its fourteen days").hasSize(1);
    }

    @Test
    void aConsentThatHasEndedOrWhoseAccountsAreArchivedIsNotCounted() {
        h.clock.set(validUntil().minus(Duration.ofDays(3)));
        h.accounts.archive(everyday());
        assertThat(facts.expiringConsents(7).getFirst().accountNames()).containsExactly("Savings");
        h.accounts.archive(savings());
        assertThat(facts.expiringConsents(7)).isEmpty();
        h.accounts.unarchive(savings());

        h.clock.set(validUntil());
        assertThat(facts.expiringConsents(7)).as("past its date").isEmpty();
    }

    // ----- bank accounts

    @Test
    void aBankAccountComesWithItsRunsAfterTheNewestSuccessNewestFirst() {
        run(everyday(), "2026-12-01T04:30:00Z", true);
        run(everyday(), "2026-12-02T04:30:00Z", false);
        run(everyday(), "2026-12-03T04:30:00Z", false);

        DataProblemNotifier.BankFact fact = facts.bankAccounts().stream().filter(bank -> bank.accountId() == everyday()).findFirst().orElseThrow();

        assertThat(fact.accountName()).isEqualTo("Everyday");
        assertThat(fact.attempts()).extracting(DataProblemNotifier.Attempt::startedAt)
                .containsExactly(Instant.parse("2026-12-03T04:30:00Z"), Instant.parse("2026-12-02T04:30:00Z"));
        assertThat(fact.attempts()).noneMatch(DataProblemNotifier.Attempt::ok);
        assertThat(facts.bankAccounts().stream().filter(bank -> bank.accountId() == savings()).findFirst().orElseThrow().attempts()).isEmpty();
    }

    @Test
    void anArchivedAccountAndAnAccountWhoseConsentEndedAreLeftOut() {
        h.accounts.archive(savings());
        assertThat(facts.bankAccounts()).extracting(DataProblemNotifier.BankFact::accountId).containsExactly(everyday());

        h.store.setStatus(consent, ConsentStatus.EXPIRED, h.clock.instant());
        assertThat(facts.bankAccounts()).isEmpty();
    }

    // ----- the two sources

    @Test
    void anAfterTaxFetchCountsAsOkOrFailedAsItWasRecordedNewestFirst() {
        afterTaxStore.insertFetch(new AfterTaxFetchRow(Instant.parse("2026-12-01T04:30:00Z"), Instant.parse("2026-12-01T04:30:02Z"), "scheduled", true, null, 200));
        afterTaxStore.insertFetch(new AfterTaxFetchRow(Instant.parse("2026-12-02T04:30:00Z"), Instant.parse("2026-12-02T04:30:02Z"), "scheduled", true,
                "older_than_known", 200));
        afterTaxStore.insertFetch(new AfterTaxFetchRow(Instant.parse("2026-12-03T04:30:00Z"), Instant.parse("2026-12-03T04:30:02Z"), "scheduled", false, "timeout", null));

        assertThat(facts.afterTax()).extracting(DataProblemNotifier.Attempt::ok).containsExactly(false, true, true);
        assertThat(facts.afterTax().getFirst().startedAt()).isEqualTo(Instant.parse("2026-12-03T04:30:00Z"));
    }

    @Test
    void aGuardedPrivateExpensesFetchCountsAsAFailure() {
        privateStore.insertFetch(fetch("2026-12-01T04:30:00Z", "ok"));
        privateStore.insertFetch(fetch("2026-12-02T04:30:00Z", "guarded"));
        privateStore.insertFetch(fetch("2026-12-03T04:30:00Z", "failed"));

        assertThat(facts.privateExpenses()).extracting(DataProblemNotifier.Attempt::ok).containsExactly(false, false, true);
    }

    @Test
    void theBusinessFixedCostsFetchesComeNewestFirstAndAFailedOneIsAFailure() {
        businessStore.insertFetch(businessFetch("2026-12-01T04:30:00Z", "ok"));
        businessStore.insertFetch(businessFetch("2026-12-02T04:30:00Z", "failed"));
        businessStore.insertFetch(businessFetch("2026-12-03T04:30:00Z", "failed"));

        assertThat(facts.businessFixedCosts()).extracting(DataProblemNotifier.Attempt::ok).containsExactly(false, false, true);
        assertThat(facts.businessFixedCosts().getFirst().startedAt()).isEqualTo(Instant.parse("2026-12-03T04:30:00Z"));
    }

    @Test
    void withoutAnyFetchAllThreeSourcesGiveNothing() {
        assertThat(facts.afterTax()).isEmpty();
        assertThat(facts.privateExpenses()).isEmpty();
        assertThat(facts.businessFixedCosts()).isEmpty();
    }

    private static BusinessFixedCostsFetchRow businessFetch(String at, String outcome) {
        Instant started = Instant.parse(at);
        return new BusinessFixedCostsFetchRow(started, started.plusSeconds(2), "scheduled", outcome, "ok".equals(outcome) ? null : "timeout", null, null, 0,
                false);
    }

    private static PrivateExpensesFetchRow fetch(String at, String outcome) {
        Instant started = Instant.parse(at);
        return new PrivateExpensesFetchRow(started, started.plusSeconds(2), "scheduled", outcome, "ok".equals(outcome) ? null : "timeout", null,
                LocalDate.parse("2026-01-01"), null, 0, 0, 0, 0, 0, false);
    }
}
