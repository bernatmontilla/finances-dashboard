package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.IncomeException.Reason;
import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The income rules on a real, migrated SQLite file, without the web layer. Fictional data only. */
class IncomeServiceTest {

    private static final String SUBSIDY_IBAN = "NL10SHOP0000000101";
    private static final String ALLOWANCE_IBAN = "NL80SHOP0000000102";
    private static final String CLIENT_IBAN = "NL53SHOP0000000103";
    private static final String BUSINESS_IBAN = "NL94XMPL0000000003";

    private IncomeService income;
    private AccountService accounts;
    private TransactionService transactions;
    private JdbcClient jdbc;
    private Account everyday;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        Clock clock = new FixedClock(LocalDate.of(2026, 12, 20));
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        income = new IncomeService(jdbc, clock, accounts, transactions);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private static LocalDate date(String day) {
        return LocalDate.parse(day);
    }

    private static YearMonth month(String text) {
        return YearMonth.parse(text);
    }

    private long pay(Account account, String day, String amount, String name, String iban) {
        return pay(account, day, eur(amount).cents(), TransactionStatus.BOOKED, name, iban);
    }

    private long pay(Account account, String day, long cents, TransactionStatus status, String name, String iban) {
        String reference = "ref-" + (++references);
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(date(day), null, cents, "EUR", name, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id())
                .query(Long.class).single();
    }

    private long pay(Account account, long cents, TransactionStatus status, String name, String iban, String day) {
        return pay(account, day, cents, status, name, iban);
    }

    private IncomeSource subsidy() {
        return income.create("Monthly subsidy", IncomeKind.REPEATING, eur("1000.00"), Rhythm.MONTHLY, date("2026-01-28"), null, "Example Client BV",
                SUBSIDY_IBAN);
    }

    private IncomeSource allowance() {
        return income.create("Monthly allowance", IncomeKind.REPEATING, eur("100.00"), Rhythm.MONTHLY, date("2026-01-10"), null, null,
                ALLOWANCE_IBAN);
    }

    private IncomeSource irregular(String name, String payerName, String payerIban) {
        return income.create(name, IncomeKind.IRREGULAR, null, null, null, null, payerName, payerIban);
    }

    private IncomeMonth.SourceMonth row(IncomeMonth month, IncomeSource source) {
        return month.sources().stream().filter(s -> s.source().id() == source.id()).findFirst().orElseThrow();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(IncomeException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    // ----- one fictional year

    @Test
    void aFictionalYearAddsUpToTheCentInEveryMonth() {
        IncomeSource subsidy = subsidy();
        IncomeSource allowance = allowance();
        IncomeSource pay = irregular("Pay from Example Client BV", null, CLIENT_IBAN);
        IncomeSource business = irregular("Business transfers", null, null);
        for (String m : new String[] {"2026-03", "2026-06", "2026-09", "2026-12"}) {
            income.setExpected(pay.id(), month(m), eur("1234.56"));
        }
        Account businessAccount = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, BUSINESS_IBAN);

        List<Long> incoming = new ArrayList<>();
        long total = 0;
        for (int m = 1; m <= 12; m++) {
            String mm = String.format("2026-%02d", m);
            // The subsidy is due on the 28th (the 28th of February is a Saturday: it arrives on the 2nd of March).
            String subsidyDay = m == 2 ? "2026-03-02" : mm + "-28";
            incoming.add(pay(everyday, subsidyDay, "1000.00", "Example Client BV", SUBSIDY_IBAN));
            total += 100000;
            if (m != 7) {
                incoming.add(pay(everyday, mm + "-10", "100.00", "Sam allowance", ALLOWANCE_IBAN));
                total += 10000;
            }
        }
        for (String day : new String[] {"2026-03-15", "2026-06-15", "2026-09-15"}) {
            incoming.add(pay(everyday, day, "1234.56", "Example Client BV", CLIENT_IBAN));
            total += 123456;
        }
        incoming.add(pay(everyday, "2026-12-15", "1300.00", "Example Client BV", CLIENT_IBAN));
        total += 130000;
        long aprilBusiness = pay(everyday, "2026-04-20", "500.00", "Example Client BV account", BUSINESS_IBAN);
        pay(everyday, "2026-08-20", "700.00", "Example Client BV account", BUSINESS_IBAN);
        long refund = pay(everyday, "2026-11-05", "25.00", "Corner Grocery", null);
        total += 50000 + 70000 + 2500;
        // The business account's own row of the same payment is not private income.
        pay(businessAccount, "2026-04-20", "-500.00", "Sam Voorbeeld", "NL51XMPL0000000001");

        // Before the owner links anything the business payments are other income.
        IncomeMonth april = income.month(month("2026-04"));
        assertThat(april.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(aprilBusiness);
        assertThat(april.otherTotal()).isEqualTo(eur("500.00"));
        assertThat(row(april, business).received()).isEqualTo(Money.zero());

        income.link(aprilBusiness, business.id(), month("2026-04"));

        assertThat(income.get(business.id()).counterpartyIban()).as("the payer is taken over from the first link").isEqualTo(BUSINESS_IBAN);
        long allIncome = 0;
        for (int m = 1; m <= 12; m++) {
            IncomeMonth month = income.month(YearMonth.of(2026, m));
            long expected = 0;
            long received = 0;
            for (IncomeMonth.SourceMonth source : month.sources()) {
                long sourceExpected = source.expected().map(Money::cents).orElse(0L);
                assertThat(source.difference().cents()).as("difference of %s in %d", source.source().name(), m)
                        .isEqualTo(source.received().cents() - sourceExpected);
                assertThat(source.received().cents()).isEqualTo(source.rows().stream().mapToLong(r -> r.amount().cents()).sum());
                expected += sourceExpected;
                received += source.received().cents();
            }
            assertThat(month.expectedTotal().cents()).as("expected total in %d", m).isEqualTo(expected);
            assertThat(month.receivedFromSources().cents()).isEqualTo(received);
            assertThat(month.otherTotal().cents()).isEqualTo(month.other().stream().mapToLong(r -> r.amount().cents()).sum());
            assertThat(month.allIncome().cents()).isEqualTo(received + month.otherTotal().cents());
            allIncome += month.allIncome().cents();
        }
        assertThat(allIncome).as("every incoming row of the year counts once, in some month").isEqualTo(total);

        IncomeMonth february = income.month(month("2026-02"));
        assertThat(row(february, subsidy).received()).as("paid on 2 March, meant for February").isEqualTo(eur("1000.00"));
        IncomeMonth march = income.month(month("2026-03"));
        assertThat(row(march, subsidy).received()).as("the 28th of March only").isEqualTo(eur("1000.00"));
        assertThat(row(march, pay).expected()).contains(eur("1234.56"));
        assertThat(row(march, pay).received()).isEqualTo(eur("1234.56"));
        assertThat(row(march, pay).difference()).isEqualTo(Money.zero());
        assertThat(march.expectedTotal()).isEqualTo(eur("2334.56"));
        assertThat(march.receivedFromSources()).isEqualTo(eur("2334.56"));

        IncomeMonth april2 = income.month(month("2026-04"));
        assertThat(row(april2, business).received()).as("linked by hand").isEqualTo(eur("500.00"));
        assertThat(row(april2, business).expected()).as("nothing expected").isEmpty();
        assertThat(row(april2, business).difference()).isEqualTo(eur("500.00"));
        assertThat(april2.other()).isEmpty();

        IncomeMonth july = income.month(month("2026-07"));
        assertThat(row(july, allowance).received()).isEqualTo(Money.zero());
        assertThat(row(july, allowance).difference()).as("the allowance did not arrive").isEqualTo(eur("-100.00"));

        IncomeMonth august = income.month(month("2026-08"));
        assertThat(row(august, business).received()).as("by payer, with no hand action").isEqualTo(eur("700.00"));
        assertThat(august.other()).isEmpty();

        IncomeMonth november = income.month(month("2026-11"));
        assertThat(november.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(refund);
        assertThat(november.otherTotal()).isEqualTo(eur("25.00"));

        IncomeMonth december = income.month(month("2026-12"));
        assertThat(row(december, pay).difference()).as("1,300.00 against 1,234.56").isEqualTo(eur("65.44"));
        assertThat(december.allIncome()).isEqualTo(eur("2400.00"));
    }

    @Test
    void aMonthWithNoSourcesAndNoIncomeShowsZeroTotals() {
        IncomeMonth month = income.month(month("2026-06"));

        assertThat(month.isEmpty()).isTrue();
        assertThat(month.expectedTotal()).isEqualTo(Money.zero());
        assertThat(month.allIncome()).isEqualTo(Money.zero());
        assertThat(month.basis()).as("a private account is in use, but it holds no transaction so it cannot deliver one (issue #703)")
                .hasValueSatisfying(b -> {
                    assertThat(b.accountIds()).isEmpty();
                    assertThat(b.oldestDelivery()).isEmpty();
                });
    }

    @Test
    void theBookkeepingAccountCountsWithoutATransactionWhenTheBuiltInSourceExists() {
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        income.ensureBusinessPaidSource();

        assertThat(income.month(month("2026-06")).basis()).hasValueSatisfying(b -> assertThat(b.accountIds()).containsExactly(bookkeeping.id()));
    }

    @Test
    void aManualAccountWithoutTransactionsDoesNotCountNextToADeliveredOne() {
        Account debt = accounts.addManual("Loan", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        pay(everyday, "2026-06-15", "10.00", "Corner Grocery", null);

        assertThat(income.month(month("2026-06")).basis()).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).containsExactly(everyday.id()).doesNotContain(debt.id());
            assertThat(b.oldestDelivery()).isPresent();
        });
    }

    @Test
    void theBasisIsTheOldestDeliveryOfThePrivateAccounts() {
        pay(everyday, "2026-06-15", "10.00", "Corner Grocery", null);

        assertThat(income.month(month("2026-06")).basis()).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).containsExactly(everyday.id());
            assertThat(b.oldestDelivery()).isPresent();
        });
    }

    // ----- what counts as income

    @Test
    void pendingOutgoingTransferAndBusinessRowsAreNeverIncome() {
        Account businessAccount = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, BUSINESS_IBAN);
        pay(everyday, "2026-06-15", 100000, TransactionStatus.PENDING, "Example Client BV", CLIENT_IBAN);
        pay(everyday, "2026-06-15", "-100.00", "Corner Grocery", null);
        long transfer = pay(everyday, "2026-06-15", "300.00", "Example Client BV account", BUSINESS_IBAN);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        pay(businessAccount, "2026-06-15", "900.00", "Example Client BV", CLIENT_IBAN);

        IncomeMonth month = income.month(month("2026-06"));

        assertThat(month.other()).as("none of them").isEmpty();
        assertThat(month.allIncome()).isEqualTo(Money.zero());
        refuse(Reason.NOT_INCOME, () -> income.unlink(transfer));
    }

    @Test
    void aBusinessPaymentToTheOwnerIsOtherIncomeUntilLinkedAndThenByPayer() {
        IncomeSource business = irregular("Business transfers", null, null);
        long first = pay(everyday, "2026-06-20", "500.00", "Example Client BV account", BUSINESS_IBAN);
        long second = pay(everyday, "2026-07-20", "600.00", "Example Client BV account", BUSINESS_IBAN);

        assertThat(income.month(month("2026-06")).other()).hasSize(1);
        income.link(first, business.id(), month("2026-06"));

        assertThat(income.get(business.id()).counterpartyIban()).isEqualTo(BUSINESS_IBAN);
        assertThat(row(income.month(month("2026-07")), business).rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(second);
        assertThat(row(income.month(month("2026-07")), business).rows().get(0).byHand()).isFalse();
    }

    // ----- hand choices

    @Test
    void aHandChoiceBeatsThePayerAndLetTheDashboardDecideBringsItBack() {
        IncomeSource subsidy = subsidy();
        long paid = pay(everyday, "2026-06-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);

        assertThat(row(income.month(month("2026-06")), subsidy).received()).isEqualTo(eur("1000.00"));

        income.unlink(paid);
        IncomeMonth unlinked = income.month(month("2026-06"));
        assertThat(row(unlinked, subsidy).received()).isEqualTo(Money.zero());
        assertThat(unlinked.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(paid);
        assertThat(unlinked.other().get(0).byHand()).isTrue();

        income.decide(paid);
        assertThat(row(income.month(month("2026-06")), subsidy).received()).isEqualTo(eur("1000.00"));
        refuse(Reason.NO_CHOICE, () -> income.decide(paid));
    }

    @Test
    void aHandLinkToTheNextMonthCountsThereAndOutsideTheNeighbouringMonthsIsRefused() {
        IncomeSource pay = irregular("Pay", "Example Client BV", null);
        long paid = pay(everyday, "2026-06-30", "1234.56", "Example Client BV", CLIENT_IBAN);

        income.link(paid, pay.id(), month("2026-07"));

        assertThat(row(income.month(month("2026-07")), pay).received()).isEqualTo(eur("1234.56"));
        assertThat(row(income.month(month("2026-06")), pay).received()).isEqualTo(Money.zero());
        refuse(Reason.MONTH_OUT_OF_RANGE, () -> income.link(paid, pay.id(), month("2026-08")));
        refuse(Reason.MONTH_OUT_OF_RANGE, () -> income.link(paid, pay.id(), month("2026-04")));
        refuse(Reason.NOT_FOUND, () -> income.link(paid, 9999, month("2026-06")));
    }

    @Test
    void aHandLinkStoresNoPayerWhenTheSourceHasOneOrAnotherSourceHasThatPayer() {
        IncomeSource withPayer = irregular("Has a payer", "Someone Else", null);
        IncomeSource empty = irregular("Empty", null, null);
        IncomeSource other = irregular("Other", null, null);
        long first = pay(everyday, "2026-06-10", "10.00", "Example Client BV", CLIENT_IBAN);
        long second = pay(everyday, "2026-06-11", "10.00", "Example Client BV", CLIENT_IBAN);

        income.link(first, withPayer.id(), month("2026-06"));
        assertThat(income.get(withPayer.id()).counterpartyIban()).as("it has a payer already").isNull();
        assertThat(income.get(withPayer.id()).counterpartyName()).isEqualTo("Someone Else");

        income.link(first, empty.id(), month("2026-06"));
        assertThat(income.get(empty.id()).counterpartyIban()).isEqualTo(CLIENT_IBAN);
        income.link(second, other.id(), month("2026-06"));
        assertThat(income.get(other.id()).hasPayer()).as("the payer belongs to another source").isFalse();
    }

    @Test
    void aHandLinkDoesNotGiveTheIbanOfAPayerKnownOnlyByNameToAnotherSource() {
        IncomeSource byName = irregular("Client by name", "Example Client BV", null);
        IncomeSource empty = irregular("Empty", null, null);
        long earlier = pay(everyday, "2026-05-10", "10.00", "Example Client BV", CLIENT_IBAN);
        long later = pay(everyday, "2026-06-10", "20.00", "Example Client BV", CLIENT_IBAN);
        assertThat(row(income.month(month("2026-05")), byName).received()).isEqualTo(eur("10.00"));

        income.link(later, empty.id(), month("2026-06"));

        assertThat(income.get(empty.id()).hasPayer()).as("the payer already counts for another source").isFalse();
        assertThat(row(income.month(month("2026-05")), byName).received()).as("past months keep their figure").isEqualTo(eur("10.00"));
        assertThat(row(income.month(month("2026-06")), empty).received()).as("the hand link still counts").isEqualTo(eur("20.00"));
        assertThat(earlier).isPositive();
    }

    @Test
    void aRowWithoutAnIbanGivesItsNameAsThePayer() {
        IncomeSource pay = irregular("Pay", null, null);
        long first = pay(everyday, "2026-06-10", "10.00", "Example  Client BV", null);

        income.link(first, pay.id(), month("2026-06"));

        assertThat(income.get(pay.id()).counterpartyName()).isEqualTo("Example  Client BV");
        long next = pay(everyday, "2026-07-10", "10.00", "example client bv", null);
        assertThat(row(income.month(month("2026-07")), pay).rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(next);
    }

    @Test
    void aRowTheOwnerChoseStaysInItsMonthWhenALaterDeliveryMovesItsBookingDate() {
        IncomeSource pay = irregular("Pay", null, null);
        long paid = pay(everyday, "2026-03-31", "100.00", "Example Client BV", CLIENT_IBAN);
        income.link(paid, pay.id(), month("2026-04"));

        jdbc.sql("update transactions set booking_date = '2026-06-02' where id = ?").param(paid).update();

        assertThat(row(income.month(month("2026-04")), pay).received()).isEqualTo(eur("100.00"));
        assertThat(income.month(month("2026-06")).other()).as("not twice").isEmpty();
    }

    @Test
    void aDeliveredIbanThatIsNotAnIbanIsNotTakenOverAsThePayer() {
        IncomeSource pay = irregular("Pay", null, null);
        long paid = pay(everyday, "2026-06-10", "10.00", "Example Client BV", "not an iban");

        income.link(paid, pay.id(), month("2026-06"));

        assertThat(income.get(pay.id()).counterpartyIban()).isNull();
        assertThat(income.get(pay.id()).counterpartyName()).as("the name is used instead").isEqualTo("Example Client BV");
        income.update(pay.id(), "Pay", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", null);
    }

    @Test
    void theBasisAlsoCoversAnArchivedAccountThatHoldsRowsOfTheMonth() {
        Account old = accounts.addManual("Old everyday", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        pay(old, "2026-06-10", "10.00", "Corner Grocery", null);
        pay(everyday, "2026-06-11", "10.00", "Corner Grocery", null); // issue #703: only an account that holds a transaction counts
        accounts.archive(old.id());

        assertThat(income.month(month("2026-06")).basis()).hasValueSatisfying(b -> assertThat(b.accountIds()).contains(old.id(), everyday.id()));
        assertThat(income.month(month("2026-05")).basis()).hasValueSatisfying(b -> assertThat(b.accountIds()).containsExactly(everyday.id()));
    }

    // ----- sources: rules

    @Test
    void twoSourcesCannotHaveTheSamePayer() {
        irregular("One", null, CLIENT_IBAN);
        irregular("Named", "Example Client BV", null);

        refuse(Reason.PAYER_TAKEN, () -> irregular("Two", null, "nl53 shop 0000 000103"));
        refuse(Reason.PAYER_TAKEN, () -> irregular("Three", "  example   CLIENT bv ", null));
        IncomeSource different = irregular("Different", "Example Telecom", null);
        refuse(Reason.PAYER_TAKEN, () -> income.update(different.id(), "Different", IncomeKind.IRREGULAR, null, null, null, null,
                "example client bv", null));
        assertThat(income.update(different.id(), "Different again", IncomeKind.IRREGULAR, null, null, null, null, "Example Telecom", null).name())
                .as("a source never clashes with itself").isEqualTo("Different again");
    }

    @Test
    void addAndEditRefuseWhatIsNotAValidSource() {
        refuse(Reason.NAME_REQUIRED, () -> income.create("  ", IncomeKind.IRREGULAR, null, null, null, null, null, null));
        refuse(Reason.NAME_TOO_LONG, () -> income.create("x".repeat(101), IncomeKind.IRREGULAR, null, null, null, null, null, null));
        refuse(Reason.INVALID_KIND, () -> income.create("Pay", null, null, null, null, null, null, null));
        refuse(Reason.AMOUNT_REQUIRED, () -> income.create("Pay", IncomeKind.REPEATING, null, Rhythm.MONTHLY, date("2026-01-01"), null, null, null));
        refuse(Reason.AMOUNT_NOT_POSITIVE,
                () -> income.create("Pay", IncomeKind.REPEATING, eur("0"), Rhythm.MONTHLY, date("2026-01-01"), null, null, null));
        refuse(Reason.AMOUNT_TOO_LARGE,
                () -> income.create("Pay", IncomeKind.REPEATING, eur("100000000.01"), Rhythm.MONTHLY, date("2026-01-01"), null, null, null));
        refuse(Reason.INVALID_RHYTHM, () -> income.create("Pay", IncomeKind.REPEATING, eur("1.00"), null, date("2026-01-01"), null, null, null));
        refuse(Reason.FIRST_DUE_REQUIRED, () -> income.create("Pay", IncomeKind.REPEATING, eur("1.00"), Rhythm.MONTHLY, null, null, null, null));
        refuse(Reason.FIRST_DUE_TOO_FAR,
                () -> income.create("Pay", IncomeKind.REPEATING, eur("1.00"), Rhythm.MONTHLY, date("2077-01-01"), null, null, null));
        refuse(Reason.END_BEFORE_FIRST_DUE,
                () -> income.create("Pay", IncomeKind.REPEATING, eur("1.00"), Rhythm.MONTHLY, date("2026-03-01"), date("2026-02-01"), null, null));
        refuse(Reason.PAYER_TOO_LONG, () -> income.create("Pay", IncomeKind.IRREGULAR, null, null, null, null, "x".repeat(101), null));
        assertThatThrownBy(() -> income.create("Pay", IncomeKind.IRREGULAR, null, null, null, null, null, "not an iban"))
                .isInstanceOf(AccountException.class);
        // Irregular: no amount, rhythm or dates.
        refuse(Reason.REPEATING_ONLY_FIELDS, () -> income.create("Pay", IncomeKind.IRREGULAR, eur("1.00"), null, null, null, null, null));
        refuse(Reason.REPEATING_ONLY_FIELDS, () -> income.create("Pay", IncomeKind.IRREGULAR, null, Rhythm.MONTHLY, null, null, null, null));
        refuse(Reason.REPEATING_ONLY_FIELDS, () -> income.create("Pay", IncomeKind.IRREGULAR, null, null, date("2026-01-01"), null, null, null));
        // The kind never changes.
        IncomeSource repeating = subsidy();
        refuse(Reason.KIND_FIXED, () -> income.update(repeating.id(), "Subsidy", IncomeKind.IRREGULAR, null, null, null, null, null, null));
        refuse(Reason.NOT_FOUND, () -> income.update(9999, "Subsidy", IncomeKind.IRREGULAR, null, null, null, null, null, null));
        assertThat(income.sources()).as("nothing was stored by a refusal").hasSize(1);
    }

    @Test
    void anEditKeepsTheExpectedAmountsAndTheChoices() {
        IncomeSource pay = irregular("Pay", null, CLIENT_IBAN);
        income.setExpected(pay.id(), month("2026-06"), eur("100.00"));
        long paid = pay(everyday, "2026-06-10", "10.00", "Example Client BV", CLIENT_IBAN);
        income.unlink(paid);

        income.update(pay.id(), "Pay renamed", IncomeKind.IRREGULAR, null, null, null, null, null, CLIENT_IBAN);

        assertThat(income.expectedOf(pay.id(), month("2026-06"))).contains(eur("100.00"));
        assertThat(income.month(month("2026-06")).other()).hasSize(1);
    }

    // ----- expected amounts of an irregular source

    @Test
    void anIrregularExpectedAmountIsSetChangedAndDeletedPerMonthAndShowsOnlyThere() {
        IncomeSource pay = irregular("Pay", null, null);

        income.setExpected(pay.id(), month("2026-06"), eur("1234.56"));
        assertThat(row(income.month(month("2026-06")), pay).expected()).contains(eur("1234.56"));
        assertThat(row(income.month(month("2026-06")), pay).difference()).as("nothing received yet").isEqualTo(eur("-1234.56"));
        assertThat(row(income.month(month("2026-07")), pay).expected()).isEmpty();
        assertThat(income.month(month("2026-07")).expectedTotal()).isEqualTo(Money.zero());

        income.setExpected(pay.id(), month("2026-06"), eur("1300.00"));
        assertThat(income.expectedOf(pay.id(), month("2026-06"))).contains(eur("1300.00"));

        income.setExpected(pay.id(), month("2026-06"), null);
        assertThat(income.expectedOf(pay.id(), month("2026-06"))).isEmpty();

        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> income.setExpected(pay.id(), month("2026-06"), eur("0.00")));
        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> income.setExpected(pay.id(), month("2026-06"), eur("-5.00")));
        refuse(Reason.NOT_IRREGULAR, () -> income.setExpected(subsidy().id(), month("2026-06"), eur("5.00")));
        refuse(Reason.NOT_FOUND, () -> income.setExpected(9999, month("2026-06"), eur("5.00")));
    }

    @Test
    void aRepeatingSourceIsExpectedOnlyInTheMonthsOfItsRhythm() {
        IncomeSource yearly = income.create("Yearly bonus", IncomeKind.REPEATING, eur("2000.00"), Rhythm.YEARLY, date("2025-12-20"), null, null, null);

        assertThat(row(income.month(month("2026-12")), yearly).expected()).contains(eur("2000.00"));
        assertThat(row(income.month(month("2026-06")), yearly).expected()).isEmpty();
        assertThat(income.month(month("2026-06")).expectedTotal()).isEqualTo(Money.zero());
    }

    // ----- removing, and what a delivery never touches

    @Test
    void removingASourceDeletesItsExpectedAmountsAndChoicesAndChangesNoTransaction() {
        IncomeSource subsidy = subsidy();
        IncomeSource pay = irregular("Pay", null, null);
        income.setExpected(pay.id(), month("2026-06"), eur("100.00"));
        long paid = pay(everyday, "2026-06-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        income.link(paid, pay.id(), month("2026-06"));
        long transactionsBefore = count("transactions");

        income.remove(pay.id());

        assertThat(count("income_expected")).isZero();
        assertThat(count("income_choice")).isZero();
        assertThat(count("transactions")).isEqualTo(transactionsBefore);
        assertThat(row(income.month(month("2026-06")), subsidy).received()).as("the payer decides again").isEqualTo(eur("1000.00"));
        refuse(Reason.NOT_FOUND, () -> income.remove(pay.id()));
    }

    @Test
    void aSecondDeliveryOfTheSameRowsChangesNoSourceExpectedAmountOrChoice() {
        IncomeSource pay = irregular("Pay", null, CLIENT_IBAN);
        subsidy();
        income.setExpected(pay.id(), month("2026-06"), eur("100.00"));
        long paid = pay(everyday, "2026-06-15", "1234.56", "Example Client BV", CLIENT_IBAN);
        income.unlink(paid);
        String before = snapshot();

        // The same rows again: through a CSV import and through a bank sync.
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(date("2026-06-15"), null, 123456, "EUR",
                "Example Client BV", CLIENT_IBAN, "Fictional payment", TransactionStatus.BOOKED, "ref-1", "raw ref-1")));
        transactions.deliverFromBank(everyday.id(), List.of(new DeliveredTransaction(date("2026-06-15"), null, 123456, "EUR",
                "Example Client BV", CLIENT_IBAN, "Fictional payment", TransactionStatus.BOOKED, "ref-1", "raw ref-1")), date("2026-06-01"));

        assertThat(snapshot()).isEqualTo(before);
        assertThat(count("transactions")).as("reading the same data twice stores nothing twice").isEqualTo(1);
    }

    private String snapshot() {
        StringBuilder all = new StringBuilder();
        for (String sql : new String[] {"select * from income_source order by id", "select * from income_expected order by source_id, month",
                "select * from income_choice order by transaction_id"}) {
            all.append(jdbc.sql(sql).query().listOfRows()).append('\n');
        }
        return all.toString();
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    // ----- the private-expenses (bookkeeping) account is never income (#170)

    /** Deliver in ascending date order: a row dated before the call's own day is never marked removed by a later call. */
    private long bookkeepingRow(String reference, String day, long cents, String name, String iban) {
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(date(day), null, cents, "EUR", name, iban,
                "Fictional private expense", TransactionStatus.BOOKED, reference, "raw " + reference)), date(day), Removal.GUARDED);
        return jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(bookkeeping.id(), reference)
                .query(Long.class).single();
    }

    @Test
    void aRefundOnTheBookkeepingAccountIsNotOtherIncome() {
        IncomeSource subsidy = subsidy();
        pay(everyday, "2026-11-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        pay(everyday, "2026-11-12", "10.00", "Corner Grocery", null);
        IncomeMonth before = income.month(month("2026-11"));

        bookkeepingRow("r1", "2026-11-15", 2500, "Corner Grocery", null);
        bookkeepingRow("r2", "2026-11-16", -1234, "Corner Grocery", null);
        IncomeMonth after = income.month(month("2026-11"));

        assertThat(after.other()).isEqualTo(before.other()).hasSize(1);
        assertThat(after.allIncome()).isEqualTo(before.allIncome());
        assertThat(after.otherTotal()).isEqualTo(before.otherTotal());
        assertThat(row(after, subsidy).received()).isEqualTo(row(before, subsidy).received());
    }

    @Test
    void aBookkeepingRowWhosePayerMatchesASourceDoesNotCountForIt() {
        IncomeSource subsidy = subsidy();
        pay(everyday, "2026-11-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        IncomeMonth before = income.month(month("2026-11"));

        bookkeepingRow("r1", "2026-11-28", 2500, "Example Client BV", SUBSIDY_IBAN);
        IncomeMonth after = income.month(month("2026-11"));

        assertThat(row(after, subsidy).received()).isEqualTo(row(before, subsidy).received());
        assertThat(row(after, subsidy).rows()).hasSize(1);
        assertThat(after.allIncome()).isEqualTo(before.allIncome());
    }

    @Test
    void aBookkeepingRowOfTheNeighbouringMonthIsNotAttributedToTheAskedMonth() {
        subsidy();
        bookkeepingRow("r1", "2026-10-31", 2500, "Corner Grocery", null);
        bookkeepingRow("r2", "2026-12-01", 2500, "Corner Grocery", null);

        assertThat(income.month(month("2026-11")).other()).isEmpty();
        assertThat(income.month(month("2026-10")).other()).isEmpty();
        assertThat(income.month(month("2026-12")).other()).isEmpty();
    }

    @Test
    void aBookkeepingRowCannotBeLinkedOrUnlinked() {
        IncomeSource subsidy = subsidy();
        long row = bookkeepingRow("r1", "2026-11-15", 2500, "Corner Grocery", null);

        refuse(Reason.NOT_INCOME, () -> income.link(row, subsidy.id(), month("2026-11")));
        refuse(Reason.NOT_INCOME, () -> income.unlink(row));
        assertThat(count("income_choice")).isZero();
    }

    @Test
    void anEarlierChoiceOnABookkeepingRowIsIgnoredButKeptAndCanBeTakenAway() {
        IncomeSource subsidy = subsidy();
        long row = bookkeepingRow("r1", "2026-11-15", 2500, "Corner Grocery", null);
        jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) values (?, ?, ?, ?)")
                .params(row, subsidy.id(), "2026-11", "2026-12-01T00:00:00Z").update();

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(month.other()).isEmpty();
        assertThat(row(month, subsidy).rows()).isEmpty();
        assertThat(count("income_choice")).isEqualTo(1);
        income.decide(row);
        assertThat(count("income_choice")).isZero();
    }

    @Test
    void theBasisNeverNamesTheBookkeepingAccountAndAnOrdinaryPrivateRowStillCounts() {
        long bookkeepingId = accounts.ensureBookkeepingAccount().id();
        bookkeepingRow("r1", "2026-11-15", 2500, "Corner Grocery", null);
        pay(everyday, "2026-11-15", "25.00", "Corner Grocery", null);

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(month.other()).hasSize(1);
        assertThat(month.other().get(0).accountId()).isEqualTo(everyday.id());
        assertThat(month.basis()).isPresent();
        assertThat(month.basis().get().accountIds()).contains(everyday.id()).doesNotContain(bookkeepingId);
    }

    // ----- time

    @Test
    void thisMonthIsTheCalendarMonthOfTodayInTheApplicationsZone() {
        assertThat(income.thisMonth()).isEqualTo(YearMonth.of(2026, 12));
    }

    // ----- rule 1 (issue #120): incoming money counts exactly once

    private void categorise(long transactionId, String category) {
        long categoryId = jdbc.sql("select id from category where name = ?").param(category).query(Long.class).single();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-12-01T00:00:00Z')")
                .params(transactionId, categoryId).update();
    }

    private void split(long transactionId, long cents, String first, String second) {
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, ?, '2026-12-01T00:00:00Z')")
                .params(transactionId, cents).update();
        int position = 0;
        for (String name : new String[] {first, second}) {
            long categoryId = jdbc.sql("select id from category where name = ?").param(name).query(Long.class).single();
            jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, ?, ?, ?)")
                    .params(transactionId, ++position, cents / 2, categoryId).update();
        }
    }

    @Test
    void incomingMoneyWithACategoryThatCountsForNoSourceIsARefundAndNotIncome() {
        subsidy();
        long refund = pay(everyday, "2026-11-12", "12.34", "Corner Grocery", "NL10SHOP0000000199");
        categorise(refund, "Groceries");
        long plain = pay(everyday, "2026-11-13", "20.00", "Corner Grocery", "NL10SHOP0000000199");

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(month.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(plain);
        assertThat(month.otherTotal()).isEqualTo(eur("20.00"));
        assertThat(month.allIncome()).isEqualTo(eur("20.00"));
    }

    @Test
    void aCategorisedRowForANewPayerIsListedAndLinkingItMakesItIncomeOfTheSourceAndNoRefund() {
        IncomeSource subsidy = subsidy();
        long refund = pay(everyday, "2026-11-12", "12.34", "Example Landlord", "NL10SHOP0000000199");
        categorise(refund, "Groceries");
        long split = pay(everyday, "2026-11-14", "100.00", "Example Landlord", null);
        split(split, 10000, "Groceries", "Shopping");
        long plain = pay(everyday, "2026-11-13", "20.00", "Corner Grocery", "NL10SHOP0000000199");

        IncomeMonth before = income.month(month("2026-11"));

        assertThat(before.categorised()).extracting(IncomeMonth.Received::transactionId).containsExactly(refund, split);
        assertThat(before.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(plain);
        assertThat(before.allIncome()).as("a refund is in no figure of the month").isEqualTo(eur("20.00"));
        assertThat(income.countedForASource(date("2026-11-01"), date("2026-11-30"))).isEmpty();
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).containsExactly(plain);

        income.link(refund, subsidy.id(), month("2026-11"));

        IncomeMonth after = income.month(month("2026-11"));
        assertThat(after.categorised()).extracting(IncomeMonth.Received::transactionId).containsExactly(split);
        assertThat(after.sources().getFirst().rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(refund);
        assertThat(after.sources().getFirst().rows().getFirst().byHand()).isTrue();
        assertThat(after.receivedFromSources()).isEqualTo(eur("12.34"));
        assertThat(after.allIncome()).isEqualTo(eur("32.34"));
        assertThat(income.countedForASource(date("2026-11-01"), date("2026-11-30"))).as("rule 1: income now, so no refund of its category")
                .containsExactly(refund);

        income.decide(refund);
        assertThat(income.month(month("2026-11")).categorised()).extracting(IncomeMonth.Received::transactionId).containsExactly(refund, split);
    }

    @Test
    void theListOfCategorisedRowsHoldsOnlyTheMonthsBookedRows() {
        long october = pay(everyday, "2026-10-12", "12.34", "Corner Grocery", null);
        categorise(october, "Groceries");
        long pending = pay(everyday, "2026-11-12", eur("12.34").cents(), TransactionStatus.PENDING, "Corner Grocery", null);
        categorise(pending, "Groceries");

        assertThat(income.month(month("2026-11")).categorised()).isEmpty();
        assertThat(income.month(month("2026-10")).categorised()).extracting(IncomeMonth.Received::transactionId).containsExactly(october);
    }

    @Test
    void incomingMoneyWithASplitThatCountsForNoSourceIsARefundAndNotIncome() {
        long refund = pay(everyday, "2026-11-12", "100.00", "Corner Grocery", null);
        split(refund, 10000, "Groceries", "Shopping");

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(month.other()).isEmpty();
        assertThat(month.allIncome()).isEqualTo(Money.zero());
    }

    @Test
    void aRuleCategoryMakesARefundJustAsAHandChoiceDoes() {
        long refund = pay(everyday, "2026-11-12", "12.34", "Corner Grocery", null);
        jdbc.sql("update transactions set rule_category_id = (select id from category where name = 'Groceries') where id = ?").param(refund)
                .update();

        assertThat(income.month(month("2026-11")).other()).isEmpty();
    }

    @Test
    void aPaymentCountedForASourceByPayerOrByHandStaysIncomeWhateverItsCategoryOrSplit() {
        IncomeSource subsidy = subsidy();
        IncomeSource irregular = irregular("Odd jobs", null, null);
        long byPayer = pay(everyday, "2026-11-28", "1234.56", "Example Client BV", SUBSIDY_IBAN);
        categorise(byPayer, "Groceries");
        long byHand = pay(everyday, "2026-11-14", "50.00", "Robin Example", null);
        income.link(byHand, irregular.id(), month("2026-11"));
        split(byHand, 5000, "Groceries", "Shopping");

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(row(month, subsidy).received()).isEqualTo(eur("1234.56"));
        assertThat(row(month, irregular).received()).isEqualTo(eur("50.00"));
        assertThat(month.allIncome()).isEqualTo(eur("1284.56"));
    }

    @Test
    void aHandChoiceOfNoSourceMakesACategorisedRowARefundAndAnUncategorisedOneOtherIncome() {
        subsidy();
        long categorised = pay(everyday, "2026-11-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        income.unlink(categorised);
        categorise(categorised, "Groceries");
        long uncategorised = pay(everyday, "2026-11-29", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        income.unlink(uncategorised);

        IncomeMonth month = income.month(month("2026-11"));

        assertThat(month.other()).extracting(IncomeMonth.Received::transactionId).containsExactly(uncategorised);
    }

    @Test
    void aPositiveUncategorisedBookkeepingRowIsNeverOtherIncomeAndNeverCountedAsIncome() {
        long row = bookkeepingRow("r1", "2026-11-15", 2500, "Corner Grocery", null);

        assertThat(income.month(month("2026-11")).other()).isEmpty();
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).doesNotContain(row);
        assertThat(income.countedForASource(date("2026-11-01"), date("2026-11-30"))).doesNotContain(row);
    }

    @Test
    void countedForASourceNamesTheRowsAttributionGivesToASourceInAnyMonthAndCountedAsIncomeAddsOtherIncome() {
        IncomeSource subsidy = subsidy();
        long byPayerForFebruary = pay(everyday, "2026-03-02", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long byHand = pay(everyday, "2026-03-05", "40.00", "Robin Example", null);
        income.link(byHand, subsidy.id(), month("2026-04"));
        long other = pay(everyday, "2026-03-06", "10.00", "Alex Sample", null);
        long refund = pay(everyday, "2026-03-07", "12.34", "Corner Grocery", null);
        categorise(refund, "Groceries");
        long outgoing = pay(everyday, "2026-03-08", "-5.00", "Corner Grocery", null);
        long pending = pay(everyday, 30000, TransactionStatus.PENDING, "Example Client BV", SUBSIDY_IBAN, "2026-03-09");
        long outsideTheRange = pay(everyday, "2026-04-02", "1000.00", "Example Client BV", SUBSIDY_IBAN);

        assertThat(income.countedForASource(date("2026-03-01"), date("2026-03-31"))).containsExactlyInAnyOrder(byPayerForFebruary, byHand);
        assertThat(income.countedAsIncome(date("2026-03-01"), date("2026-03-31")))
                .containsExactlyInAnyOrder(byPayerForFebruary, byHand, other)
                .doesNotContain(refund, outgoing, pending, outsideTheRange);
    }

    @Test
    void theRangeOfCountedForASourceIsTheBookingDateAndBothEndsAreIncluded() {
        subsidy();
        long first = pay(everyday, "2026-03-01", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long last = pay(everyday, "2026-03-31", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        pay(everyday, "2026-02-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        pay(everyday, "2026-04-01", "1000.00", "Example Client BV", SUBSIDY_IBAN);

        assertThat(income.countedForASource(date("2026-03-01"), date("2026-03-31"))).containsExactlyInAnyOrder(first, last);
    }

    private static final class FixedClock extends Clock {
        private final Instant now;

        FixedClock(LocalDate day) {
            now = day.atTime(12, 0).toInstant(ZoneOffset.UTC);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    // ----- "Paid by the business": the built-in source of the private expenses (issue #296)

    private IncomeSource paidByTheBusiness() {
        income.ensureBusinessPaidSource();
        return income.sources().stream().filter(IncomeSource::builtIn).findFirst().orElseThrow();
    }

    @Test
    void theBuiltInSourceIsOneIrregularRowWhateverHowOftenItIsEnsured() {
        income.ensureBusinessPaidSource();
        income.ensureBusinessPaidSource();

        assertThat(income.sources()).singleElement().satisfies(source -> {
            assertThat(source.builtIn()).isTrue();
            assertThat(source.name()).isEqualTo(IncomeService.BUSINESS_PAID_NAME).isEqualTo("Paid by the business");
            assertThat(source.kind()).isEqualTo(IncomeKind.IRREGULAR);
            assertThat(source.hasPayer()).isFalse();
        });
        assertThat(subsidy().builtIn()).as("an ordinary source is not built in").isFalse();
    }

    @Test
    void whatItReceivedIsWhatTheExpensesOfTheMonthAddUpToAPurchaseAddingAndARefundLowering() {
        IncomeSource paid = paidByTheBusiness();
        bookkeepingRow("p1", "2026-10-31", -9900, "Corner Grocery", null);
        bookkeepingRow("p2", "2026-11-05", -1234, "Corner Grocery", null);
        bookkeepingRow("p3", "2026-11-20", 200, "Corner Grocery", null);
        bookkeepingRow("p4", "2026-12-01", -500, "Corner Grocery", null);

        IncomeMonth november = income.month(month("2026-11"));

        assertThat(row(november, paid).received()).isEqualTo(eur("10.34"));
        assertThat(row(november, paid).rows()).extracting(IncomeMonth.Received::byHand).containsOnly(false);
        assertThat(november.receivedFromSources()).isEqualTo(eur("10.34"));
        assertThat(november.allIncome()).isEqualTo(eur("10.34"));
        assertThat(row(income.month(month("2026-10")), paid).received()).isEqualTo(eur("99.00"));
        assertThat(row(income.month(month("2026-12")), paid).received()).isEqualTo(eur("5.00"));
    }

    @Test
    void aTransferARemovedExpenseAndAPendingRowAreNotWhatTheBusinessPaid() {
        IncomeSource paid = paidByTheBusiness();
        long transfer = bookkeepingRow("t1", "2026-11-05", -5000, "Sam Voorbeeld", "NL51XMPL0000000001");
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        long removed = bookkeepingRow("t2", "2026-11-06", -700, "Corner Grocery", null);
        jdbc.sql("update transactions set no_longer_reported_at = '2026-11-30T10:00:00Z' where id = ?").param(removed).update();
        bookkeepingRow("t3", "2026-11-07", -100, "Corner Grocery", null);
        jdbc.sql("update transactions set status = 'pending' where reference = 't3'").update();

        assertThat(row(income.month(month("2026-11")), paid).received()).isEqualTo(Money.zero());
    }

    @Test
    void withoutTheBuiltInSourceTheExpensesAddNothingAndNoBankRowIsAffected() {
        IncomeSource subsidy = subsidy();
        bookkeepingRow("p1", "2026-11-05", -1234, "Corner Grocery", null);
        pay(everyday, "2026-11-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);

        IncomeMonth november = income.month(month("2026-11"));

        assertThat(november.allIncome()).isEqualTo(eur("1000.00"));
        assertThat(row(november, subsidy).received()).isEqualTo(eur("1000.00"));
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).as("a bookkeeping row is never a bank income row").hasSize(1);
    }

    @Test
    void theBuiltInSourceTakesExpectedAmountsLikeAnyIrregularSourceAndRefusesEditsAndLinks() {
        IncomeSource paid = paidByTheBusiness();
        long bank = pay(everyday, "2026-11-15", "25.00", "Corner Grocery", null);

        income.setExpected(paid.id(), month("2026-11"), eur("200.00"));

        assertThat(income.expectedOf(paid.id(), month("2026-11"))).contains(eur("200.00"));
        refuse(Reason.BUILT_IN, () -> income.update(paid.id(), "Another name", IncomeKind.IRREGULAR, null, null, null, null, null, null));
        refuse(Reason.BUILT_IN, () -> income.link(bank, paid.id(), month("2026-11")));
        assertThat(income.get(paid.id()).name()).isEqualTo(IncomeService.BUSINESS_PAID_NAME);
        assertThat(income.get(paid.id()).hasPayer()).isFalse();
        assertThat(count("income_choice")).isZero();
    }

    @Test
    void theBuiltInSourceCanBeRenamedAndNothingElseChanges() {
        IncomeSource paid = paidByTheBusiness();
        income.setExpected(paid.id(), month("2026-11"), eur("200.00"));
        bookkeepingRow("p1", "2026-11-05", -1234, "Corner Grocery", null);

        IncomeSource renamed = income.renameBuiltIn(paid.id(), "  Company card  ");

        assertThat(renamed.name()).isEqualTo("Company card");
        assertThat(renamed.builtIn()).isTrue();
        assertThat(renamed.kind()).isEqualTo(IncomeKind.IRREGULAR);
        assertThat(renamed.hasPayer()).isFalse();
        assertThat(renamed.createdAt()).isEqualTo(paid.createdAt());
        assertThat(income.expectedOf(paid.id(), month("2026-11"))).contains(eur("200.00"));
        assertThat(row(income.month(month("2026-11")), income.get(paid.id())).received()).isEqualTo(eur("12.34"));
        assertThat(income.month(month("2026-11")).sources()).extracting(r -> r.source().name()).contains("Company card");
    }

    @Test
    void renamingTheBuiltInSourceRefusesABlankOrTooLongNameAnOrdinarySourceAndAnUnknownIdAndChangesNothing() {
        IncomeSource paid = paidByTheBusiness();
        IncomeSource subsidy = subsidy();

        refuse(Reason.NAME_REQUIRED, () -> income.renameBuiltIn(paid.id(), "   "));
        refuse(Reason.NAME_REQUIRED, () -> income.renameBuiltIn(paid.id(), null));
        refuse(Reason.NAME_TOO_LONG, () -> income.renameBuiltIn(paid.id(), "x".repeat(AccountService.MAX_NAME_LENGTH + 1)));
        refuse(Reason.NOT_BUILT_IN, () -> income.renameBuiltIn(subsidy.id(), "Another name"));
        refuse(Reason.NOT_FOUND, () -> income.renameBuiltIn(999_999L, "Another name"));

        assertThat(income.get(paid.id()).name()).isEqualTo(IncomeService.BUSINESS_PAID_NAME);
        assertThat(income.get(subsidy.id()).name()).isEqualTo("Monthly subsidy");
        assertThat(income.renameBuiltIn(paid.id(), "x".repeat(AccountService.MAX_NAME_LENGTH)).name()).hasSize(AccountService.MAX_NAME_LENGTH);
    }

    @Test
    void aRenamedBuiltInSourceKeepsItsNameWhenTheExpensesAreFetchedAgainAndStillRefusesEditsLinksAndPausing() {
        IncomeSource paid = paidByTheBusiness();
        income.renameBuiltIn(paid.id(), "Company card");
        long bank = pay(everyday, "2026-11-15", "25.00", "Corner Grocery", null);

        income.ensureBusinessPaidSource();
        bookkeepingRow("p1", "2026-11-05", -1234, "Corner Grocery", null);
        income.ensureBusinessPaidSource();

        assertThat(income.sources().stream().filter(IncomeSource::builtIn)).singleElement().satisfies(source -> {
            assertThat(source.id()).isEqualTo(paid.id());
            assertThat(source.name()).isEqualTo("Company card");
        });
        refuse(Reason.BUILT_IN, () -> income.update(paid.id(), "Another name", IncomeKind.IRREGULAR, null, null, null, null, null, null));
        refuse(Reason.BUILT_IN, () -> income.link(bank, paid.id(), month("2026-11")));
        refuse(Reason.BUILT_IN, () -> income.pause(paid.id()));
        assertThat(income.get(paid.id()).name()).isEqualTo("Company card");
    }

    @Test
    void aRenamedBuiltInSourceThatIsRemovedAndMadeAgainTakesTheChosenNameBack() {
        IncomeSource paid = paidByTheBusiness();
        income.renameBuiltIn(paid.id(), "Company card");
        income.remove(paid.id());
        assertThat(income.sources()).isEmpty();

        income.ensureBusinessPaidSource();

        assertThat(income.sources().stream().filter(IncomeSource::builtIn)).singleElement().satisfies(source -> {
            assertThat(source.name()).isEqualTo("Company card");
            assertThat(source.kind()).isEqualTo(IncomeKind.IRREGULAR);
            assertThat(source.hasPayer()).isFalse();
        });
    }

    @Test
    void theLastChosenNameWinsAndASourceThatWasNeverRenamedIsMadeAgainUnderTheDefaultName() {
        IncomeSource first = paidByTheBusiness();
        income.remove(first.id());
        income.ensureBusinessPaidSource();
        assertThat(income.sources().getFirst().name()).as("never renamed").isEqualTo(IncomeService.BUSINESS_PAID_NAME);

        IncomeSource second = income.sources().getFirst();
        income.renameBuiltIn(second.id(), "Company card");
        income.renameBuiltIn(second.id(), "  Business card  ");
        income.remove(second.id());
        income.ensureBusinessPaidSource();

        assertThat(income.sources()).singleElement().satisfies(source -> assertThat(source.name()).isEqualTo("Business card"));
    }

    @Test
    void aRefusedRenameKeepsTheStoredName() {
        IncomeSource paid = paidByTheBusiness();
        income.renameBuiltIn(paid.id(), "Company card");

        refuse(Reason.NAME_REQUIRED, () -> income.renameBuiltIn(paid.id(), "  "));
        income.remove(paid.id());
        income.ensureBusinessPaidSource();

        assertThat(income.sources().getFirst().name()).isEqualTo("Company card");
    }

    @Test
    void theBuiltInSourceCannotBeRemovedWhileExpensesAreStoredAndCanBeWhenNoneAre() {
        IncomeSource paid = paidByTheBusiness();
        income.setExpected(paid.id(), month("2026-11"), eur("200.00"));
        bookkeepingRow("p1", "2026-11-05", -1234, "Corner Grocery", null);

        refuse(Reason.HAS_EXPENSES, () -> income.remove(paid.id()));

        assertThat(income.find(paid.id())).isPresent();
        assertThat(income.expectedOf(paid.id(), month("2026-11"))).contains(eur("200.00"));

        jdbc.sql("delete from transactions where account_id = ?").param(accounts.bookkeepingAccount().orElseThrow().id()).update();
        income.remove(paid.id());
        assertThat(income.find(paid.id())).isEmpty();
        income.ensureBusinessPaidSource();
        assertThat(income.sources()).hasSize(1);
    }

    @Test
    void theReceivedFigureRestsOnThePrivateExpensesSourceOnlyWhileTheBuiltInSourceExists() {
        long bookkeepingId = accounts.ensureBookkeepingAccount().id();
        bookkeepingRow("p1", "2026-11-05", -1234, "Corner Grocery", null);
        pay(everyday, "2026-11-15", "25.00", "Corner Grocery", null);
        assertThat(income.month(month("2026-11")).basis().orElseThrow().accountIds()).doesNotContain(bookkeepingId);

        paidByTheBusiness();

        assertThat(income.month(month("2026-11")).basis().orElseThrow().accountIds()).contains(everyday.id(), bookkeepingId);
    }

    // ----- a repayment of an advance is not income (issue #156)

    /** A -90.00 dinner of the owner with 30.00 advanced for Robin Example, and the incoming row that pays 30.00 of it back. Returns the incoming row. */
    private long repayment(String payerName, String payerIban) {
        long dinner = pay(everyday, "2026-11-10", -9000, TransactionStatus.BOOKED, "Corner Grocery", SUBSIDY_IBAN);
        long back = pay(everyday, "2026-11-20", "30.00", payerName, payerIban);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -9000, '2026-11-10T10:00:00Z')").param(dinner).update();
        jdbc.sql("insert into split_advance (id, transaction_id, position, amount_cents, person) values (1, ?, 1, -3000, 'Robin Example')").param(dinner).update();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (1, ?, 3000, '2026-11-21T10:00:00Z')")
                .param(back).update();
        return back;
    }

    @Test
    void aLinkedRepaymentIsNeitherOtherIncomeNorIncomeOfASourceWhosePayerMatchesAndUnlinkingBringsItBack() {
        IncomeSource allowance = irregular("Pocket money from Robin", "Robin Example", ALLOWANCE_IBAN);
        long back = repayment("Robin Example", ALLOWANCE_IBAN);

        IncomeMonth linked = income.month(month("2026-11"));

        assertThat(linked.other()).extracting(IncomeMonth.Received::transactionId).doesNotContain(back);
        assertThat(row(linked, allowance).rows()).extracting(IncomeMonth.Received::transactionId).doesNotContain(back);
        assertThat(row(linked, allowance).received()).isEqualTo(Money.zero());
        assertThat(income.countedForASource(date("2026-11-01"), date("2026-11-30"))).doesNotContain(back);
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).doesNotContain(back);

        jdbc.sql("delete from advance_settlement").update();

        IncomeMonth unlinked = income.month(month("2026-11"));
        assertThat(row(unlinked, allowance).rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(back);
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).contains(back);
    }

    @Test
    void aRepaymentLargerThanWhatItPaysBackCountsTheRestAsIncomeOfItsSourceOrAsOtherIncome() {
        IncomeSource allowance = irregular("Pocket money from Robin", "Robin Example", ALLOWANCE_IBAN);
        long back = repayment("Robin Example", ALLOWANCE_IBAN);
        jdbc.sql("update transactions set amount_cents = 5000 where id = ?").param(back).update(); // 50.00 came in, 30.00 of it pays back the advance

        IncomeMonth partly = income.month(month("2026-11"));

        assertThat(row(partly, allowance).rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(back);
        assertThat(row(partly, allowance).received()).as("only the rest of it is income").isEqualTo(eur("20.00"));
        assertThat(income.countedForASource(date("2026-11-01"), date("2026-11-30"))).contains(back);

        jdbc.sql("update transactions set counterparty_name = 'Somebody Else', counterparty_iban = 'NL53SHOP0000000103' where id = ?").param(back).update();

        IncomeMonth other = income.month(month("2026-11"));
        assertThat(other.other()).singleElement().satisfies(r -> {
            assertThat(r.transactionId()).isEqualTo(back);
            assertThat(r.amount()).isEqualTo(eur("20.00"));
        });
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).contains(back);

        jdbc.sql("update transactions set amount_cents = 3000 where id = ?").param(back).update(); // linked for all of it again

        assertThat(income.month(month("2026-11")).other()).isEmpty();
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).doesNotContain(back);
    }

    @Test
    void aLinkedRepaymentWithNoMatchingSourceIsNotOtherIncomeAndComesBackWhenUnlinked() {
        long back = repayment("Robin Example", ALLOWANCE_IBAN);

        assertThat(income.month(month("2026-11")).other()).extracting(IncomeMonth.Received::transactionId).doesNotContain(back);
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).doesNotContain(back);

        jdbc.sql("delete from advance_settlement").update();

        assertThat(income.month(month("2026-11")).other()).extracting(IncomeMonth.Received::transactionId).contains(back);
        assertThat(income.countedAsIncome(date("2026-11-01"), date("2026-11-30"))).contains(back);
    }

    @Test
    void aHandLinkOfARepaymentRowToASourceIsRefused() {
        IncomeSource allowance = irregular("Pocket money from Robin", "Robin Example", ALLOWANCE_IBAN);
        long back = repayment("Robin Example", ALLOWANCE_IBAN);

        refuse(Reason.REPAYMENT, () -> income.link(back, allowance.id(), month("2026-11")));
        refuse(Reason.REPAYMENT, () -> income.unlink(back));

        assertThat(jdbc.sql("select count(*) from income_choice").query(Long.class).single()).isZero();
    }

    // ----- the rows of one source on the transactions page (issue #248)

    @Test
    void theRowsOfASourceAreTheOnesTheIncomePageCountsForItByPayerByHandLinkAndNotTheOnesUnlinkedOrOutsideTheDates() {
        IncomeSource subsidy = subsidy();
        IncomeSource allowance = allowance();
        long first = pay(everyday, "2026-06-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long second = pay(everyday, "2026-07-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long unlinked = pay(everyday, "2026-08-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long byHand = pay(everyday, "2026-08-02", "55.00", "Robin Example", null);
        long elsewhere = pay(everyday, "2026-06-10", "100.00", "Example Landlord", ALLOWANCE_IBAN);
        pay(everyday, "2026-06-11", "9.00", "Corner Grocery", null);
        pay(everyday, "2026-06-12", -500, TransactionStatus.BOOKED, "Example Energy", SUBSIDY_IBAN);
        income.unlink(unlinked);
        income.link(byHand, subsidy.id(), month("2026-08"));

        assertThat(income.rowsOfSource(subsidy.id(), null, null)).containsExactly(first, second, byHand);
        assertThat(income.rowsOfSource(allowance.id(), null, null)).containsExactly(elsewhere);
        assertThat(income.rowsOfSource(subsidy.id(), date("2026-07-01"), date("2026-07-31"))).containsExactly(second);
        assertThat(income.rowsOfSource(9999, null, null)).isEmpty();
    }

    @Test
    void aFilterWithTheRowsOfASourceListsOnlyThemAndTheTotalsAddOnlyThem() {
        IncomeSource subsidy = subsidy();
        pay(everyday, "2026-06-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        pay(everyday, "2026-07-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        pay(everyday, "2026-07-29", "5.00", "Corner Grocery", null);
        TransactionFilter filter = TransactionFilter.none()
                .withIncomeRows(new TransactionFilter.IncomeRows(subsidy.id(), income.rowsOfSource(subsidy.id(), null, null)));

        assertThat(transactions.search(filter, 0).items()).hasSize(2);
        assertThat(transactions.totals(filter).count()).isEqualTo(2);
        assertThat(transactions.totals(filter).incoming()).isEqualTo(eur("2000.00"));
        assertThat(filter.isEmpty()).isFalse();
        // A source without rows lists nothing: never "no filter".
        TransactionFilter none = TransactionFilter.none().withIncomeRows(new TransactionFilter.IncomeRows(9999, List.of()));
        assertThat(transactions.search(none, 0).items()).isEmpty();
        assertThat(transactions.totals(none).count()).isZero();
    }

    // ----- other income on the transactions page (issue #671)

    @Test
    void theRowsOfOtherIncomeAreTheOnesTheIncomePageListsAsOtherIncomeAndNoOtherRow() {
        IncomeSource subsidy = subsidy();
        long other = pay(everyday, "2026-06-11", "9.00", "Corner Grocery", null);
        long otherLater = pay(everyday, "2026-07-11", "20.00", "Corner Grocery", null);
        pay(everyday, "2026-06-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long refund = pay(everyday, "2026-06-12", "12.34", "Corner Grocery", null);
        categorise(refund, "Groceries");
        long split = pay(everyday, "2026-06-13", "100.00", "Corner Grocery", null);
        split(split, 10000, "Groceries", "Shopping");
        long unlinked = pay(everyday, "2026-06-14", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        income.unlink(unlinked);
        long byHand = pay(everyday, "2026-06-15", "55.00", "Robin Example", null);
        income.link(byHand, subsidy.id(), month("2026-06"));
        pay(everyday, "2026-06-17", -500, TransactionStatus.BOOKED, "Example Energy", null);
        pay(everyday, "2026-06-18", eur("7.00").cents(), TransactionStatus.PENDING, "Corner Grocery", null);

        assertThat(income.otherIncomeRows(null, null)).containsExactlyInAnyOrder(other, otherLater, unlinked);
        assertThat(income.otherIncomeRows(date("2026-06-01"), date("2026-06-30"))).containsExactlyInAnyOrder(other, unlinked);
        assertThat(income.otherIncomeRows(date("2026-07-01"), date("2026-07-31"))).containsExactly(otherLater);
        assertThat(income.month(month("2026-06")).other()).extracting(IncomeMonth.Received::transactionId)
                .containsExactlyInAnyOrder(other, unlinked);
        assertThat(income.otherIncomeRows(null, null)).as("no source's row is also other income")
                .doesNotContainAnyElementsOf(income.rowsOfSource(subsidy.id(), null, null));
    }

    @Test
    void aFilterWithTheRowsOfOtherIncomeListsOnlyThemAndAnEmptyOneListsNothing() {
        subsidy();
        pay(everyday, "2026-07-28", "1000.00", "Example Client BV", SUBSIDY_IBAN);
        long other = pay(everyday, "2026-07-29", "5.00", "Corner Grocery", null);
        TransactionFilter filter = TransactionFilter.none()
                .withIncomeRows(TransactionFilter.IncomeRows.other(income.otherIncomeRows(null, null).stream().toList()));

        assertThat(transactions.search(filter, 0).items()).extracting(Transaction::id).containsExactly(other);
        assertThat(transactions.totals(filter).incoming()).isEqualTo(eur("5.00"));
        assertThat(filter.incomeRows().isOther()).isTrue();
        TransactionFilter none = TransactionFilter.none().withIncomeRows(TransactionFilter.IncomeRows.other(List.of()));
        assertThat(transactions.search(none, 0).items()).as("never \"no filter\"").isEmpty();
    }

    // ----- adding an irregular source with this month's expected amount (issue #530)

    @Test
    void anIrregularSourceIsAddedWithTheExpectedAmountOfThisMonthInOneStep() {
        IncomeSource source = income.create("Extras", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", CLIENT_IBAN,
                month("2026-12"), eur("1234.56"));

        assertThat(income.expectedOf(source.id(), month("2026-12"))).contains(eur("1234.56"));
        assertThat(jdbc.sql("select count(*) from income_expected").query(Integer.class).single()).isEqualTo(1);
        IncomeSource plain = income.create("More", IncomeKind.IRREGULAR, null, null, null, null, null, null, null, null);
        assertThat(income.expectedOf(plain.id(), month("2026-12"))).isEmpty();
    }

    @Test
    void aRefusedExpectedAmountStoresNeitherTheSourceNorTheAmount() {
        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> income.create("A", IncomeKind.IRREGULAR, null, null, null, null, null, null, month("2026-12"),
                eur("0.00")));
        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> income.create("B", IncomeKind.IRREGULAR, null, null, null, null, null, null, month("2026-12"),
                Money.eur(-100)));
        refuse(Reason.AMOUNT_TOO_LARGE, () -> income.create("C", IncomeKind.IRREGULAR, null, null, null, null, null, null, month("2026-12"),
                eur("100000000.01")));
        refuse(Reason.MONTH_INVALID, () -> income.create("D", IncomeKind.IRREGULAR, null, null, null, null, null, null, null, eur("10.00")));
        refuse(Reason.EXPECTED_IRREGULAR_ONLY, () -> income.create("E", IncomeKind.REPEATING, eur("100.00"), Rhythm.MONTHLY, date("2026-12-01"),
                null, null, null, month("2026-12"), eur("10.00")));

        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from income_expected").query(Integer.class).single()).isZero();
    }
}
