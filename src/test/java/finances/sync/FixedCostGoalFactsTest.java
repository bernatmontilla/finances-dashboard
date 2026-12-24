package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import finances.accounts.Account;
import finances.accounts.Kind;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.money.Money;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import java.util.List;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The real goal facts of the fixed-cost and goal notifications (issue #458): "past its date" is the goals page's own flag. Fictional data only. */
class FixedCostGoalFactsTest {

    @TempDir
    Path folder;

    BankHarness h;
    SavingsGoalService goals;
    FixedCostGoalFacts facts;
    Account savings;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2026-11-01T12:00:00Z"));
        goals = new SavingsGoalService(h.jdbc, h.clock, h.accounts);
        facts = new FixedCostGoalFacts(h.fixedCosts, goals, h.proposals);
        savings = h.accounts.addManual("Example Bank savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        h.accounts.addBalance(savings.id(), Money.eur(10000), LocalDate.parse("2026-11-01"));
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private void daysLater() {
        h.clock.set(Instant.parse("2026-11-29T12:00:00Z"));
    }

    private void monthly(String counterparty, String iban, long cents) {
        for (String day : List.of("2026-08-05", "2026-09-05", "2026-10-05")) {
            String reference = counterparty + day;
            h.transactions.deliver(savings.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, -cents, "EUR", counterparty, iban,
                    "Fictional", TransactionStatus.BOOKED, reference, "raw " + reference)));
        }
    }

    @Test
    void anOpenProposalIsFoundWithItsYearlyCostAndACounterpartyWithAnAccountNumberHasNoName() {
        monthly("Example Gym", null, 1_000);
        monthly("Robin Example", "NL10SHOP0000000101", 2_000);
        h.proposals.detect();

        assertThat(facts.found()).extracting(FixedCostGoalNotifier.Found::name, FixedCostGoalNotifier.Found::perYear)
                .containsExactlyInAnyOrder(tuple("Example Gym", Money.eur(12_000)), tuple(null, Money.eur(24_000)));

        h.proposals.proposals().forEach(proposal -> h.proposals.reject(proposal.id()));
        assertThat(facts.found()).isEmpty();
    }

    @Test
    void anOpenGoalPastItsDateWithTheTargetNotMetIsListed() {
        var goal = goals.add(savings.id(), "Holiday", Money.eur(50000), LocalDate.parse("2026-11-20"), null);
        daysLater();

        assertThat(facts.pastDateGoals()).containsExactly(new FixedCostGoalNotifier.PastDateGoal(goal.id(), "Holiday", "Example Bank savings", Money.eur(50000), LocalDate.parse("2026-11-20")));
    }

    @Test
    void aGoalOnItsDateOrBeforeItOrWithoutADateIsNotListed() {
        goals.add(savings.id(), "On the day", Money.eur(50000), LocalDate.parse("2026-11-29"), Money.eur(1000));
        goals.add(savings.id(), "Later", Money.eur(50000), LocalDate.parse("2026-12-31"), Money.eur(1000));
        goals.add(savings.id(), "No date", Money.eur(50000), null, Money.eur(1000));
        daysLater();

        assertThat(facts.pastDateGoals()).isEmpty();
    }

    @Test
    void aGoalWhoseTargetIsMetAReachedGoalAndAGoalOnAnArchivedAccountAreNotListed() {
        goals.add(savings.id(), "Met", Money.eur(1000), LocalDate.parse("2026-11-20"), Money.eur(1000));
        var reached = goals.add(savings.id(), "Reached", Money.eur(50000), LocalDate.parse("2026-11-20"), Money.eur(1000));
        goals.markReached(reached.id());
        Account other = h.accounts.addManual("Example Bank old savings", Scope.PRIVATE, Kind.SAVINGS, "NL67XMPL0000000004");
        h.accounts.addBalance(other.id(), Money.eur(100), LocalDate.parse("2026-11-01"));
        goals.add(other.id(), "On an old account", Money.eur(50000), LocalDate.parse("2026-11-20"), Money.eur(100));
        h.accounts.archive(other.id());
        daysLater();

        assertThat(facts.pastDateGoals()).isEmpty();
    }

    @Test
    void aPausedGoalPastItsDateAndOneWithoutABalanceAreListedLikeTheGoalsPageFlagsThem() {
        var paused = goals.add(savings.id(), "Paused", Money.eur(50000), LocalDate.parse("2026-11-20"), Money.eur(1000));
        goals.pause(paused.id());
        Account empty = h.accounts.addManual("Example Bank empty savings", Scope.PRIVATE, Kind.SAVINGS, "NL94XMPL0000000003");
        var noBalance = goals.add(empty.id(), "No balance", Money.eur(50000), LocalDate.parse("2026-11-20"), null);
        daysLater();

        assertThat(facts.pastDateGoals()).extracting(FixedCostGoalNotifier.PastDateGoal::goalId).containsExactlyInAnyOrder(paused.id(), noBalance.id());
    }
}
