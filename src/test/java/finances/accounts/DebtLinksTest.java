package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.DebtException.Reason;
import finances.money.DebtSchedule;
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

/**
 * The payments of a debt linked to transactions (issue #287) on a real, migrated SQLite file, without the web layer. The fictional loan
 * and its rows are the hand calculation of {@code docs/decisions/287-debt-links.md}: 10,000.00 owed on 2026-01-31, 6.000%, 200.00 a
 * month, today 2026-05-04.
 */
class DebtLinksTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-05-04T10:00:00Z"), ZoneOffset.UTC);
    private static final String LOAN_IBAN = "NL67XMPL0000000004";
    private static final String OTHER_IBAN = "NL80SHOP0000000102";

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private DebtService debts;
    private Account loan;
    private Account current;
    private Account business;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        accounts = new AccountService(jdbc, NOW);
        transactions = new TransactionService(jdbc, NOW, new DataSourceTransactionManager(dataSource));
        debts = new DebtService(jdbc, NOW, accounts);
        loan = accounts.addManual("Car loan", Scope.PRIVATE, Kind.DEBT, LOAN_IBAN);
        current = accounts.addManual("Private current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        business = accounts.addManual("Business current", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        debts.addTerms(loan.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"));
        accounts.addBalance(loan.id(), Money.parse("10000.00"), LocalDate.of(2026, 1, 31));
    }

    private long pay(Account from, String day, String amount, String iban) {
        String reference = "ref-" + ++references;
        transactions.deliver(from.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, -Money.parse(amount).cents(), "EUR",
                "Example Bank", iban, "Fictional loan", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long pay(String day, String amount) {
        return pay(current, day, amount, LOAN_IBAN);
    }

    private List<Long> proposed() {
        return debts.proposals(loan.id()).stream().map(DebtProposal::transactionId).toList();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DebtException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    // ----- what is suggested

    @Test
    void theSuggestionsAreExactlyTheRowsOfTheHandCalculationAndTheWindowFollowsTheConfirmedLink() {
        long beforeBalance = pay("2026-01-25", "200.00");
        long farOff = pay("2026-02-10", "500.00");
        long march2 = pay("2026-03-02", "210.00");
        long march20 = pay("2026-03-20", "200.00");
        long otherCounterparty = pay(current, "2026-04-03", "199.00", OTHER_IBAN);
        long otherScope = pay(business, "2026-04-28", "200.00", LOAN_IBAN);
        long may3 = pay("2026-05-03", "190.00");

        // no confirmed link yet: no date rule, newest first
        assertThat(proposed()).containsExactly(may3, march20, march2);
        assertThat(proposed()).doesNotContain(beforeBalance, farOff, otherCounterparty, otherScope);

        debts.link(loan.id(), march2);

        // 18 days from 03-02 and 13 from 04-02, both more than 7: no longer suggested; 05-03 is 1 day from 05-02
        assertThat(proposed()).containsExactly(may3);
        debts.link(loan.id(), may3);
        assertThat(proposed()).isEmpty();
        assertThat(debts.paid(loan.id())).containsExactlyInAnyOrder(
                new DebtSchedule.Paid(LocalDate.of(2026, 3, 2), 21_000), new DebtSchedule.Paid(LocalDate.of(2026, 5, 3), 19_000));
    }

    @Test
    void theAmountMustBeWithinATenthOfTheMonthlyPaymentInForceThatDay() {
        long close = pay("2026-02-27", "180.00");
        long tooFar = pay("2026-03-30", "179.99");
        long tooMuch = pay("2026-04-29", "220.01");
        long outOfTheMonthsTerms = pay("2026-05-01", "500.00");

        assertThat(proposed()).containsExactly(close);
        debts.addTerms(loan.id(), null, LocalDate.of(2026, 4, 1), 6_000, Money.parse("500.00"));
        assertThat(proposed()).containsExactlyInAnyOrder(close, outOfTheMonthsTerms);
        assertThat(proposed()).doesNotContain(tooFar, tooMuch);
    }

    @Test
    void aPauseOrNoTermsOnTheDayProposesNothing() {
        pay("2026-03-30", "200.00");
        debts.setKind(loan.id(), DebtKind.STUDENT);
        debts.addTerms(loan.id(), null, LocalDate.of(2026, 3, 1), 6_000, Money.parse("0.00"));
        assertThat(proposed()).isEmpty();

        Account lonely = accounts.addManual("Old loan", Scope.PRIVATE, Kind.DEBT, "NL24XMPL0000000002");
        assertThat(debts.proposals(lonely.id())).isEmpty();
    }

    @Test
    void aPendingRowMoneyInAndTheLoanAccountItselfAreNotSuggested() {
        String reference = "pending-1";
        transactions.deliver(current.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 3, 2), null, -20_000, "EUR", "Example Bank",
                LOAN_IBAN, "Fictional", TransactionStatus.PENDING, reference, "raw")));
        pay("2026-03-30", "200.00");
        long income = pay(current, "2026-04-02", "-200.00", LOAN_IBAN); // money in, not spending
        pay(loan, "2026-04-30", "200.00", LOAN_IBAN); // booked on the loan account itself

        assertThat(proposed()).hasSize(1).doesNotContain(income);
    }

    @Test
    void theLendersIbanWinsOverTheAccountsAndAMatchByNameNeedsNoIban() {
        long loanIban = pay("2026-03-30", "200.00");
        long byName = pay(current, "2026-04-29", "200.00", null);
        jdbc.sql("update transactions set counterparty_name = 'Sample  SAVINGS Bank' where id = ?").param(byName).update();
        assertThat(proposed()).containsExactly(loanIban);

        debts.setLender(loan.id(), "sample savings bank", "");
        assertThat(proposed()).containsExactly(byName);

        debts.setLender(loan.id(), "Sample Savings Bank", "nl53 shop 0000 0001 03");
        assertThat(debts.lender(loan.id())).hasValueSatisfying(l -> {
            assertThat(l.counterpartyIban()).isEqualTo("NL53SHOP0000000103");
            assertThat(l.counterpartyName()).isEqualTo("Sample Savings Bank");
        });
        long viaLender = pay(current, "2026-02-27", "200.00", "NL53SHOP0000000103");
        assertThat(proposed()).containsExactly(viaLender);
    }

    @Test
    void withNoLenderAndNoAccountIbanThereAreNoSuggestions() {
        Account noIban = accounts.addManual("Family loan", Scope.PRIVATE, Kind.DEBT, "");
        debts.addTerms(noIban.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 0, Money.parse("200.00"));
        accounts.addBalance(noIban.id(), Money.parse("1000.00"), LocalDate.of(2026, 1, 31));
        pay("2026-03-30", "200.00");

        assertThat(debts.proposals(noIban.id())).isEmpty();
    }

    @Test
    void anArchivedAccountHasNoSuggestionsAndRefusesEveryWrite() {
        long row = pay("2026-03-30", "200.00");
        debts.link(loan.id(), row);
        long other = pay("2026-04-29", "200.00");
        accounts.archive(loan.id());

        assertThat(debts.proposals(loan.id())).isEmpty();
        refuse(Reason.ARCHIVED, () -> debts.link(loan.id(), other));
        refuse(Reason.ARCHIVED, () -> debts.reject(loan.id(), other));
        refuse(Reason.ARCHIVED, () -> debts.unlink(loan.id(), row));
        refuse(Reason.ARCHIVED, () -> debts.setLender(loan.id(), "Example Bank", ""));
        assertThat(count("debt_link")).isEqualTo(1);
    }

    // ----- confirm, remove, dismiss

    @Test
    void aRowThatIsNoLongerSuggestedCannotBeConfirmedAndNothingIsStored() {
        long farOff = pay("2026-02-10", "500.00");
        long good = pay("2026-03-30", "200.00");

        refuse(Reason.PROPOSAL_GONE, () -> debts.link(loan.id(), farOff));
        debts.link(loan.id(), good);
        refuse(Reason.PROPOSAL_GONE, () -> debts.link(loan.id(), good)); // twice stores one link
        refuse(Reason.NOT_FOUND, () -> debts.link(loan.id(), 987_654));
        assertThat(count("debt_link")).isEqualTo(1);
    }

    @Test
    void aRowLinkedToOneDebtIsNotSuggestedForAnother() {
        Account second = accounts.addManual("Second loan", Scope.PRIVATE, Kind.DEBT, "NL24XMPL0000000002");
        debts.addTerms(second.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"));
        accounts.addBalance(second.id(), Money.parse("5000.00"), LocalDate.of(2026, 1, 31));
        debts.setLender(second.id(), "Example Bank", LOAN_IBAN);
        long row = pay("2026-03-30", "200.00");
        assertThat(debts.proposals(second.id())).extracting(DebtProposal::transactionId).containsExactly(row);

        debts.link(loan.id(), row);

        assertThat(debts.proposals(second.id())).isEmpty();
        refuse(Reason.PROPOSAL_GONE, () -> debts.link(second.id(), row));
    }

    @Test
    void aDismissedRowIsNotSuggestedAgainForThatDebtAndTheLinkCanBeRemoved() {
        long row = pay("2026-03-30", "200.00");
        long kept = pay("2026-04-29", "200.00");

        debts.reject(loan.id(), row);
        debts.reject(loan.id(), row); // twice stores one
        assertThat(proposed()).containsExactly(kept);
        assertThat(count("debt_link_rejection")).isEqualTo(1);

        debts.link(loan.id(), kept);
        assertThat(debts.links(loan.id())).singleElement().satisfies(l -> {
            assertThat(l.transactionId()).isEqualTo(kept);
            assertThat(l.bookingDate()).isEqualTo(LocalDate.of(2026, 4, 29));
            assertThat(l.accountName()).isEqualTo("Private current");
            assertThat(l.amount()).isEqualTo(Money.parse("200.00"));
        });
        debts.unlink(loan.id(), kept);
        assertThat(debts.links(loan.id())).isEmpty();
        assertThat(proposed()).containsExactly(kept);
        refuse(Reason.NOT_FOUND, () -> debts.unlink(loan.id(), kept));
    }

    @Test
    void aLinkWhoseRowIsLaterCorrectedToMoneyInOrZeroIsLeftOutOfTheListAndTheCalculation() {
        long row = pay("2026-04-29", "200.00");
        long other = pay("2026-05-29", "200.00");
        debts.link(loan.id(), row);
        debts.link(loan.id(), other);

        jdbc.sql("update transactions set amount_cents = 20000 where id = ?").param(row).update();
        assertThat(debts.links(loan.id())).extracting(DebtLink::transactionId).containsExactly(other);
        assertThat(debts.paid(loan.id())).containsExactly(new DebtSchedule.Paid(LocalDate.of(2026, 5, 29), 20_000));

        jdbc.sql("update transactions set amount_cents = 0 where id = ?").param(row).update();
        assertThat(debts.paid(loan.id())).hasSize(1);
        assertThat(count("debt_link")).isEqualTo(2); // nothing the owner entered is removed
    }

    @Test
    void aLinkOfAnotherDebtCannotBeRemovedThroughThisOne() {
        Account second = accounts.addManual("Second loan", Scope.PRIVATE, Kind.DEBT, "NL24XMPL0000000002");
        debts.addTerms(second.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"));
        long row = pay("2026-03-30", "200.00");
        debts.link(loan.id(), row);

        refuse(Reason.NOT_FOUND, () -> debts.unlink(second.id(), row));
        assertThat(count("debt_link")).isEqualTo(1);
    }

    // ----- the lender

    @Test
    void theLenderIsCheckedAndBothFieldsEmptyRemovesIt() {
        refuse(Reason.LENDER_IBAN_INVALID, () -> debts.setLender(loan.id(), "", "not an iban"));
        refuse(Reason.LENDER_TOO_LONG, () -> debts.setLender(loan.id(), "x".repeat(101), ""));
        Account notDebt = current;
        refuse(Reason.NOT_DEBT, () -> debts.setLender(notDebt.id(), "Example Bank", ""));
        Account noKind = accounts.addManual("Loan without terms", Scope.PRIVATE, Kind.DEBT, "");
        refuse(Reason.KIND_REQUIRED, () -> debts.setLender(noKind.id(), "Example Bank", ""));
        assertThat(count("debt_lender")).isZero();

        debts.setLender(loan.id(), "Example Bank", "");
        assertThat(debts.lender(loan.id())).hasValueSatisfying(l -> assertThat(l.counterpartyIban()).isNull());
        debts.setLender(loan.id(), "  ", " ");
        assertThat(debts.lender(loan.id())).isEmpty();
    }

    @Test
    void changingOrRemovingTheLenderKeepsEveryLinkAndDismissal() {
        long linked = pay("2026-03-30", "200.00");
        long dismissed = pay("2026-04-29", "200.00");
        debts.link(loan.id(), linked);
        debts.reject(loan.id(), dismissed);

        debts.setLender(loan.id(), "Sample Savings Bank", "");
        debts.setLender(loan.id(), "", "");

        assertThat(debts.links(loan.id())).hasSize(1);
        assertThat(count("debt_link_rejection")).isEqualTo(1);
    }

    @Test
    void aDebtWithALenderOrALinkCannotChangeKindAwayFromDebt() {
        debts.setLender(loan.id(), "Example Bank", "");
        assertThatThrownBy(() -> accounts.update(loan.id(), "Car loan", Scope.PRIVATE, Kind.CURRENT, LOAN_IBAN)).isInstanceOf(AccountException.class);
    }

    @Test
    void theStoredRowsAreReadInTheOrderOfTheExport() {
        long first = pay("2026-03-30", "200.00");
        long second = pay("2026-04-29", "200.00");
        debts.setLender(loan.id(), "Example Bank", LOAN_IBAN);
        debts.link(loan.id(), second);
        debts.reject(loan.id(), first);

        assertThat(debts.storedLenders()).singleElement().satisfies(l -> assertThat(l.accountId()).isEqualTo(loan.id()));
        assertThat(debts.storedLinks()).singleElement().satisfies(l -> assertThat(l.transactionId()).isEqualTo(second));
        assertThat(debts.storedRejections()).singleElement().satisfies(r -> {
            assertThat(r.accountId()).isEqualTo(loan.id());
            assertThat(r.transactionId()).isEqualTo(first);
        });
    }

    // ----- the monthly payment as a fixed cost (issue #288)

    private FixedCostService fixedCosts() {
        return new FixedCostService(jdbc, NOW, accounts, transactions);
    }

    @Test
    void aFixedCostCanBeLinkedToADebtAndTheLinkGoesWhenTheFixedCostIsRemoved() {
        assertThat(debts.fixedCostId(loan.id())).isEmpty();
        FixedCost cost = fixedCosts().create("Car loan", Scope.PRIVATE, Money.parse("200.00"), finances.money.Rhythm.MONTHLY, LocalDate.of(2026, 6, 1),
                "Example Bank", LOAN_IBAN, null);

        debts.linkFixedCost(loan.id(), cost.id());

        assertThat(debts.fixedCostId(loan.id())).hasValue(cost.id());
        assertThat(debts.storedFixedCostLinks()).extracting(StoredDebtFixedCost::accountId, StoredDebtFixedCost::fixedCostId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(loan.id(), cost.id()));
        fixedCosts().remove(cost.id());
        assertThat(debts.fixedCostId(loan.id())).as("the owner removed the fixed cost: the link goes with it").isEmpty();
    }

    @Test
    void linkingAgainReplacesTheLinkAndAFixedCostBelongsToOneDebtOnly() {
        Account second = accounts.addManual("Student loan", Scope.PRIVATE, Kind.DEBT, null);
        debts.addTerms(second.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 0, Money.parse("50.00"));
        FixedCostService costs = fixedCosts();
        FixedCost one = costs.create("Car loan", Scope.PRIVATE, Money.parse("200.00"), finances.money.Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);
        FixedCost two = costs.create("Car loan 2", Scope.PRIVATE, Money.parse("200.00"), finances.money.Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);

        debts.linkFixedCost(loan.id(), one.id());
        debts.linkFixedCost(loan.id(), two.id());

        assertThat(debts.fixedCostId(loan.id())).hasValue(two.id());
        assertThatThrownBy(() -> debts.linkFixedCost(second.id(), two.id())).as("one fixed cost, one debt").isNotNull();
    }

    @Test
    void anAccountThatIsNoDebtWithATermsKindCannotBeLinked() {
        FixedCost cost = fixedCosts().create("Gym", Scope.PRIVATE, Money.parse("20.00"), finances.money.Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);

        refuse(Reason.NOT_DEBT, () -> debts.linkFixedCost(current.id(), cost.id()));
        Account noKind = accounts.addManual("Old loan", Scope.PRIVATE, Kind.DEBT, null);
        refuse(Reason.KIND_REQUIRED, () -> debts.linkFixedCost(noKind.id(), cost.id()));
    }

    @Test
    void theMonthlyPaymentInForceTodayIsOfferedAndAPauseOrNoTermsOffersNothing() {
        assertThat(debts.paymentInForce(loan.id())).hasValue(Money.parse("200.00"));
        debts.addTerms(loan.id(), DebtKind.GENERAL, LocalDate.of(2026, 9, 1), 6_000, Money.parse("250.00"));
        assertThat(debts.paymentInForce(loan.id())).as("a later rate is not in force yet").hasValue(Money.parse("200.00"));
        Account student = accounts.addManual("Student loan", Scope.PRIVATE, Kind.DEBT, null);
        assertThat(debts.paymentInForce(student.id())).isEmpty();
        debts.addTerms(student.id(), DebtKind.STUDENT, LocalDate.of(2026, 1, 1), 0, Money.parse("0.00"));
        assertThat(debts.paymentInForce(student.id())).as("a pause has no payment").isEmpty();
    }

    // ----- asking again about a dismissed suggestion (issue #560)

    @Test
    void aDismissedSuggestionIsListedAndAskingAgainSuggestsItAgainAndKeepsEverythingElse() {
        long row = pay("2026-03-02", "210.00");
        long other = pay("2026-04-02", "200.00");
        debts.reject(loan.id(), row);
        debts.reject(loan.id(), other);

        assertThat(debts.dismissed(loan.id())).extracting(DebtProposal::transactionId).containsExactly(other, row);
        assertThat(debts.dismissed(loan.id()).getLast().amount()).isEqualTo(Money.parse("210.00"));
        assertThat(proposed()).isEmpty();

        debts.askAgain(loan.id(), row);

        assertThat(proposed()).containsExactly(row);
        assertThat(debts.dismissed(loan.id())).extracting(DebtProposal::transactionId).containsExactly(other);
        assertThat(count("debt_link_rejection")).isEqualTo(1);
        assertThat(count("debt_link")).isZero();
    }

    @Test
    void askingAgainAboutARowThatWasNotDismissedIsNotFoundAndAnArchivedDebtRefuses() {
        long row = pay("2026-03-02", "210.00");
        refuse(Reason.NOT_FOUND, () -> debts.askAgain(loan.id(), row));

        debts.reject(loan.id(), row);
        accounts.archive(loan.id());
        refuse(Reason.ARCHIVED, () -> debts.askAgain(loan.id(), row));
        assertThat(count("debt_link_rejection")).isEqualTo(1);
    }

    @Test
    void aDismissalOfAnotherDebtIsNotListedNorTakenBack() {
        long row = pay("2026-03-02", "210.00");
        Account second = accounts.addManual("Second loan", Scope.PRIVATE, Kind.DEBT, null);
        debts.addTerms(second.id(), DebtKind.GENERAL, LocalDate.of(2026, 1, 1), 6_000, Money.parse("200.00"));
        debts.reject(loan.id(), row);

        assertThat(debts.dismissed(second.id())).isEmpty();
        refuse(Reason.NOT_FOUND, () -> debts.askAgain(second.id(), row));
        assertThat(debts.dismissed(loan.id())).hasSize(1);
    }
}
