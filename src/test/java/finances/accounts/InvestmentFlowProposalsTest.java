package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.InvestmentException.Reason;
import finances.accounts.InvestmentFlow.Direction;
import finances.money.Money;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Deposits and withdrawals proposed from transfers (issue #279) on a real, migrated SQLite file, without the web layer. */
class InvestmentFlowProposalsTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-20T10:00:00Z"), ZoneOffset.UTC);
    private static final String CURRENT = "NL51XMPL0000000001";
    private static final String FUND = "NL24XMPL0000000002";
    private static final String OTHER_FUND = "NL94XMPL0000000003";

    private JdbcClient jdbc;
    private TransferService transfers;
    private InvestmentService investments;
    private InvestmentFlowProposals proposals;
    private long current;
    private long fund;
    private int nextTransaction = 1;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        AccountService accounts = new AccountService(jdbc, NOW);
        transfers = new TransferService(jdbc, NOW, new DataSourceTransactionManager(dataSource));
        investments = new InvestmentService(jdbc, NOW, accounts);
        proposals = new InvestmentFlowProposals(jdbc, NOW, investments);
        current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, CURRENT).id();
        fund = accounts.addManual("Investments", Scope.PRIVATE, Kind.INVESTMENT, FUND).id();
    }

    private int tx(long account, String day, long cents, String iban) {
        int id = nextTransaction++;
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                        + "raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, 'booked', 'csv', ?, 1, 'raw line', '2026-06-16T10:00:00Z', "
                        + "'2026-06-16T10:00:00Z')")
                .params(id, account, day, cents, iban, "f" + id).update();
        return id;
    }

    private List<InvestmentFlowProposal> open() {
        transfers.recognise();
        return proposals.proposals(fund);
    }

    @Test
    void anUnpairedTransferToTheInvestmentIbanIsProposedAsADepositWhenTheAccountHasNoTransactions() {
        int out = tx(current, "2026-06-10", -10_000, FUND);

        List<InvestmentFlowProposal> open = open();

        assertThat(open).hasSize(1);
        InvestmentFlowProposal proposal = open.getFirst();
        assertThat(proposal.transactionId()).isEqualTo(out);
        assertThat(proposal.amount()).isEqualTo(Money.eur(10_000));
        assertThat(proposal.direction()).isEqualTo(Direction.DEPOSIT);
        assertThat(proposal.date()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(proposal.otherAccountName()).isEqualTo("Everyday");
    }

    @Test
    void aTransferFromTheInvestmentAccountIsAWithdrawal() {
        tx(current, "2026-06-10", 25_000, FUND);

        assertThat(open()).singleElement().satisfies(p -> {
            assertThat(p.amount()).isEqualTo(Money.eur(-25_000));
            assertThat(p.direction()).isEqualTo(Direction.WITHDRAWAL);
        });
    }

    @Test
    void aPairedTransferIsProposedOnceFromTheInvestmentAccountsOwnRow() {
        tx(current, "2026-06-10", -10_000, FUND);
        int in = tx(fund, "2026-06-11", 10_000, null);

        assertThat(open()).singleElement().satisfies(p -> {
            assertThat(p.transactionId()).isEqualTo(in);
            assertThat(p.amount()).isEqualTo(Money.eur(10_000));
            assertThat(p.otherAccountName()).isEqualTo("Everyday");
        });
    }

    @Test
    void whenTheInvestmentSideArrivesLaterTheConfirmedOtherSideIsNotProposedAgain() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();
        proposals.confirm(fund, out, false);

        tx(fund, "2026-06-11", 10_000, null);

        assertThat(open()).isEmpty();
        assertThat(investments.flows(fund)).hasSize(1);
    }

    @Test
    void whatIsNoTransferOrIsSpendingIsNeverProposed() {
        tx(current, "2026-06-10", -4_000, "NL10SHOP0000000101");
        tx(current, "2026-06-10", -5_000, null);

        assertThat(open()).isEmpty();
    }

    @Test
    void aTransferBetweenTwoInvestmentAccountsIsProposedOnlyFromEachAccountsOwnRow() {
        long other = new AccountService(jdbc, NOW).addManual("Other fund", Scope.PRIVATE, Kind.INVESTMENT, OTHER_FUND).id();
        int out = tx(fund, "2026-06-10", -10_000, OTHER_FUND);

        transfers.recognise();

        assertThat(proposals.proposals(fund)).singleElement().satisfies(p -> assertThat(p.transactionId()).isEqualTo(out));
        assertThat(proposals.proposals(fund).getFirst().amount()).isEqualTo(Money.eur(-10_000));
        assertThat(proposals.proposals(other)).isEmpty();
    }

    @Test
    void aPairedTransferBetweenTwoInvestmentAccountsIsAWithdrawalOnOneAndADepositOnTheOtherEvenAfterOneIsConfirmed() {
        long other = new AccountService(jdbc, NOW).addManual("Other fund", Scope.PRIVATE, Kind.INVESTMENT, OTHER_FUND).id();
        int out = tx(fund, "2026-06-10", -10_000, OTHER_FUND);
        int in = tx(other, "2026-06-10", 10_000, FUND);
        transfers.recognise();

        proposals.confirm(other, in, false);

        assertThat(proposals.proposals(fund)).singleElement().satisfies(p -> {
            assertThat(p.transactionId()).isEqualTo(out);
            assertThat(p.amount()).isEqualTo(Money.eur(-10_000));
        });
    }

    @Test
    void aTransferWithBothSidesUnpairedIsProposedOnceSoItCannotBeCountedTwice() {
        // Six days apart: more than PAIR_DAYS, so recognise() leaves both unpaired; the same money as the account's own row.
        tx(current, "2026-06-03", -10_000, FUND);
        int in = tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(open()).singleElement().satisfies(p -> assertThat(p.transactionId()).isEqualTo(in));
        proposals.confirm(fund, in, false);

        assertThat(open()).isEmpty();
        assertThat(investments.flows(fund)).hasSize(1);
    }

    @Test
    void anOwnRowArrivingMoreThanAPairingLaterIsNotProposedWhenTheOtherSideWasConfirmedAlready() {
        // The other account's row is confirmed first; the account's own row comes six days later (more than PAIR_DAYS), so it stays unpaired.
        int out = tx(current, "2026-06-03", -10_000, FUND);
        transfers.recognise();
        proposals.confirm(fund, out, false);

        tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(open()).isEmpty();
        assertThat(investments.flows(fund)).hasSize(1);
    }

    @Test
    void anOwnRowIsStillProposedBesideAFlowConfirmedFromAnotherOwnRowOfTheSameAmount() {
        int first = tx(fund, "2026-06-03", 10_000, CURRENT);
        transfers.recognise();
        proposals.confirm(fund, first, false);

        int second = tx(fund, "2026-06-05", 10_000, CURRENT);

        assertThat(open()).singleElement().satisfies(p -> assertThat(p.transactionId()).isEqualTo(second));
    }

    /**
     * A flow confirmed from the other account's row while that row is still unpaired (its own row had not arrived yet): the owner's earlier
     * answer. Own rows in these tests carry the other account's IBAN, so they are transfers; the ones meant to stay unpaired are booked
     * more than {@link TransferService#PAIR_DAYS} days from the source row.
     */
    private int confirmedFlowFromOtherAccount(String day, long cents) {
        int source = tx(current, day, -cents, FUND);
        transfers.recognise();
        proposals.confirm(fund, source, false);
        return source;
    }

    private List<Long> openIds() {
        return open().stream().map(InvestmentFlowProposal::transactionId).toList();
    }

    private long pairedWith(int transaction) {
        return jdbc.sql("select transfer_with from transactions where id = ?").param(transaction).query(Long.class).single();
    }

    @Test
    void aFlowFromAnUnpairedRowHidesOneUnpairedOwnRowOfTheSameAmountWithinTheWindow() {
        confirmedFlowFromOtherAccount("2026-06-03", 10_000);
        tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(open()).isEmpty();
    }

    @Test
    void aSeparateDepositIsProposedWhenTheFlowsSourceRowIsPairedWithAnotherOwnRow() {
        int source = confirmedFlowFromOtherAccount("2026-06-03", 10_000);
        int paired = tx(fund, "2026-06-05", 10_000, CURRENT);
        int separate = tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(openIds()).containsExactly((long) separate);
        assertThat(pairedWith(source)).isEqualTo(paired);
    }

    @Test
    void aSeparateWithdrawalIsProposedWhenTheFlowsSourceRowIsPairedWithAnotherOwnRow() {
        int source = tx(current, "2026-06-03", 10_000, FUND);
        transfers.recognise();
        proposals.confirm(fund, source, false);
        int paired = tx(fund, "2026-06-05", -10_000, CURRENT);
        int separate = tx(fund, "2026-06-09", -10_000, CURRENT);

        assertThat(openIds()).containsExactly((long) separate);
        assertThat(pairedWith(source)).isEqualTo(paired);
    }

    @Test
    void anOwnRowThatPairsWithTheFlowsSourceIsNotProposedAndHidesNoSeparateRow() {
        int source = confirmedFlowFromOtherAccount("2026-06-03", 10_000);
        // Exactly PAIR_DAYS after the source row: the farthest day that still pairs.
        int paired = tx(fund, "2026-06-07", 10_000, CURRENT);
        int separate = tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(openIds()).containsExactly((long) separate);
        assertThat(pairedWith(source)).isEqualTo(paired);
    }

    @Test
    void ofTwoOwnRowsWithinTheWindowTheCloserOneIsHiddenAndTheOtherProposed() {
        confirmedFlowFromOtherAccount("2026-06-10", 10_000);
        int farther = tx(fund, "2026-06-03", 10_000, CURRENT);
        tx(fund, "2026-06-05", 10_000, CURRENT);

        assertThat(openIds()).containsExactly((long) farther);
    }

    @Test
    void ofTwoOwnRowsEquallyCloseTheEarlierBookingIsHidden() {
        confirmedFlowFromOtherAccount("2026-06-10", 10_000);
        tx(fund, "2026-06-05", 10_000, CURRENT);
        int later = tx(fund, "2026-06-15", 10_000, CURRENT);

        assertThat(openIds()).containsExactly((long) later);
    }

    @Test
    void theWindowIncludesSevenDaysAndNotEight() {
        confirmedFlowFromOtherAccount("2026-06-01", 10_000);
        tx(fund, "2026-06-08", 10_000, CURRENT);
        assertThat(open()).isEmpty();

        int eight = tx(fund, "2026-06-09", 10_000, CURRENT);
        assertThat(openIds()).containsExactly((long) eight);
    }

    @Test
    void anOppositeSignOrAnotherAmountIsNeverHidden() {
        confirmedFlowFromOtherAccount("2026-06-03", 10_000);
        int opposite = tx(fund, "2026-06-09", -10_000, CURRENT);
        int other = tx(fund, "2026-06-09", 10_001, CURRENT);

        assertThat(openIds()).containsExactlyInAnyOrder((long) opposite, (long) other);
    }

    @Test
    void twoFlowsHideTwoOwnRowsAndNoRowTwice() {
        confirmedFlowFromOtherAccount("2026-06-03", 10_000);
        confirmedFlowFromOtherAccount("2026-06-04", 10_000);
        tx(fund, "2026-06-09", 10_000, CURRENT);
        tx(fund, "2026-06-10", 10_000, CURRENT);
        assertThat(open()).isEmpty();

        int third = tx(fund, "2026-06-11", 10_000, CURRENT);
        assertThat(openIds()).containsExactly((long) third);
    }

    @Test
    void anOwnRowThatAlreadyBacksItsOwnFlowIsNotUsedUpByAnotherRowsFlow() {
        int source = tx(current, "2026-06-09", -10_000, FUND);
        int own = tx(fund, "2026-06-04", 10_000, CURRENT);
        int later = tx(fund, "2026-06-15", 10_000, CURRENT);
        transfers.recognise();
        investments.addLinkedFlow(fund, 10_000, LocalDate.of(2026, 6, 9), source);
        investments.addLinkedFlow(fund, 10_000, LocalDate.of(2026, 6, 4), own);

        // The flow of the current account's row stands for the later own row (the earlier one has a flow of its own), so nothing is
        // proposed a second time.
        assertThat(openIds()).doesNotContain((long) later).isEmpty();
    }

    @Test
    void aRejectedOwnRowAlsoHidesTheOtherAccountsRowOfTheSameMoney() {
        tx(current, "2026-06-03", -10_000, FUND);
        int in = tx(fund, "2026-06-09", 10_000, CURRENT);
        transfers.recognise();
        proposals.reject(fund, in);

        assertThat(open()).isEmpty();
    }

    @Test
    void anotherAccountsRowOfAnotherAmountIsStillProposedBesideTheOwnRow() {
        int out = tx(current, "2026-06-03", -7_000, FUND);
        int in = tx(fund, "2026-06-09", 10_000, CURRENT);

        assertThat(open()).extracting(InvestmentFlowProposal::transactionId).containsExactlyInAnyOrder((long) out, (long) in);
    }

    @Test
    void anArchivedAccountGetsNoProposals() {
        tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();
        jdbc.sql("update account set archived = 1 where id = ?").param(fund).update();

        assertThat(proposals.proposals(fund)).isEmpty();
    }

    // ----- the owner's answers

    @Test
    void confirmingMakesAFlowDatedTheBookingDayLinkedToItsTransactionAndItIsNotProposedAgain() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();

        InvestmentFlow flow = proposals.confirm(fund, out, false);

        assertThat(flow.amount()).isEqualTo(Money.eur(10_000));
        assertThat(flow.date()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(flow.transactionId()).isEqualTo((long) out);
        assertThat(proposals.proposals(fund)).isEmpty();
        assertThatThrownBy(() -> proposals.confirm(fund, out, false)).isInstanceOfSatisfying(InvestmentException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.PROPOSAL_NOT_OPEN));
        assertThat(investments.flows(fund)).hasSize(1);
    }

    @Test
    void aFlowTypedByHandForTheSameMoneyIsOfferedAndConfirmingAnotherOneIsRefusedUntilTheOwnerSaysItIsSeparate() {
        InvestmentFlow typed = investments.addFlow(fund, Direction.DEPOSIT, Money.eur(10_000), LocalDate.of(2026, 6, 8));
        investments.addFlow(fund, Direction.DEPOSIT, Money.eur(10_000), LocalDate.of(2026, 5, 1)); // too far away
        investments.addFlow(fund, Direction.DEPOSIT, Money.eur(9_999), LocalDate.of(2026, 6, 10)); // another amount
        int out = tx(current, "2026-06-10", -10_000, FUND);

        InvestmentFlowProposal proposal = open().getFirst();

        assertThat(proposal.matches()).extracting(InvestmentFlow::id).containsExactly(typed.id());
        assertThatThrownBy(() -> proposals.confirm(fund, out, false)).isInstanceOfSatisfying(InvestmentException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.MATCHING_FLOW));
        assertThat(investments.flows(fund)).hasSize(3);

        proposals.confirm(fund, out, true);

        assertThat(investments.flows(fund)).hasSize(4);
    }

    @Test
    void linkingATypedFlowCountsTheMoneyOnceAndChangesNothingElseAboutIt() {
        InvestmentFlow typed = investments.addFlow(fund, Direction.DEPOSIT, Money.eur(10_000), LocalDate.of(2026, 6, 8));
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();

        proposals.link(fund, out, typed.id());

        InvestmentFlow linked = investments.getFlow(fund, typed.id());
        assertThat(linked.transactionId()).isEqualTo((long) out);
        assertThat(linked.date()).isEqualTo(typed.date());
        assertThat(linked.amount()).isEqualTo(typed.amount());
        assertThat(linked.enteredAt()).isEqualTo(typed.enteredAt());
        assertThat(proposals.proposals(fund)).isEmpty();
        assertThat(investments.flows(fund).stream().mapToLong(f -> f.amount().cents()).sum()).isEqualTo(10_000);
    }

    @Test
    void aFlowThatDoesNotMatchOrIsLinkedAlreadyCannotBeLinked() {
        InvestmentFlow far = investments.addFlow(fund, Direction.DEPOSIT, Money.eur(10_000), LocalDate.of(2026, 4, 1));
        int first = tx(current, "2026-06-10", -10_000, FUND);
        int second = tx(current, "2026-06-12", -10_000, FUND);
        transfers.recognise();

        assertThatThrownBy(() -> proposals.link(fund, first, far.id())).isInstanceOfSatisfying(InvestmentException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.FLOW_NOT_MATCHING));

        InvestmentFlow close = investments.addFlow(fund, Direction.DEPOSIT, Money.eur(10_000), LocalDate.of(2026, 6, 11));
        proposals.link(fund, first, close.id());
        assertThatThrownBy(() -> proposals.link(fund, second, close.id())).isInstanceOfSatisfying(InvestmentException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.FLOW_NOT_MATCHING));
    }

    @Test
    void aRejectionHidesTheTransferAndTheOwnerCanTakeItBack() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();

        proposals.reject(fund, out);

        assertThat(proposals.proposals(fund)).isEmpty();
        assertThat(proposals.rejections(fund)).singleElement().satisfies(r -> {
            assertThat(r.transactionId()).isEqualTo(out);
            assertThat(r.amount()).isEqualTo(Money.eur(10_000));
        });
        assertThat(investments.flows(fund)).isEmpty();

        proposals.undoRejection(fund, out);

        assertThat(proposals.rejections(fund)).isEmpty();
        assertThat(proposals.proposals(fund)).hasSize(1);
        assertThatThrownBy(() -> proposals.undoRejection(fund, out)).isInstanceOfSatisfying(InvestmentException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.REJECTION_NOT_FOUND));
    }

    @Test
    void aSyncAndARecognitionNeverChangeWhatTheOwnerAnswered() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();
        proposals.reject(fund, out);
        int confirmedOut = tx(current, "2026-06-11", -2_000, FUND);
        transfers.recognise();
        proposals.confirm(fund, confirmedOut, false);

        transfers.recognise();
        transfers.recognise();

        assertThat(proposals.proposals(fund)).isEmpty();
        assertThat(investments.flows(fund)).hasSize(1);
        assertThat(proposals.rejections(fund)).hasSize(1);
        assertThat(investments.storedRejections()).singleElement().satisfies(r -> assertThat(r.transactionId()).isEqualTo(out));
    }

    @Test
    void aProposalOfAnotherAccountOrOfNoTransferCannotBeAnswered() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        int spending = tx(current, "2026-06-10", -500, "NL10SHOP0000000101");
        transfers.recognise();
        long other = new AccountService(jdbc, NOW).addManual("Other fund", Scope.PRIVATE, Kind.INVESTMENT, OTHER_FUND).id();

        for (Runnable answer : List.<Runnable>of(() -> proposals.confirm(other, out, false), () -> proposals.reject(other, out),
                () -> proposals.confirm(fund, spending, false), () -> proposals.reject(fund, spending), () -> proposals.confirm(fund, 999, false))) {
            assertThatThrownBy(answer::run).isInstanceOfSatisfying(InvestmentException.class,
                    e -> assertThat(e.reason()).isEqualTo(Reason.PROPOSAL_NOT_OPEN));
        }
    }

    @Test
    void aSecondConfirmOfTheSameTransactionIsRefusedAsNotOpenInsteadOfFailing() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();
        proposals.confirm(fund, out, false);

        assertThatThrownBy(() -> investments.addLinkedFlow(fund, 10_000, LocalDate.of(2026, 6, 10), out))
                .isInstanceOfSatisfying(InvestmentException.class, e -> assertThat(e.reason()).isEqualTo(Reason.PROPOSAL_NOT_OPEN));
        assertThat(investments.flows(fund)).hasSize(1);
    }

    @Test
    void takingARejectionBackIsRefusedForAnArchivedAccount() {
        int out = tx(current, "2026-06-10", -10_000, FUND);
        transfers.recognise();
        proposals.reject(fund, out);
        jdbc.sql("update account set archived = 1 where id = ?").param(fund).update();

        assertThatThrownBy(() -> proposals.undoRejection(fund, out))
                .isInstanceOfSatisfying(InvestmentException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));
        assertThat(investments.storedRejections()).hasSize(1);
    }
}
