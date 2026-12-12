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
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Proposing income sources from repeating incoming money on a real, migrated SQLite file, without the web layer. Fictional data only. */
class IncomeProposalServiceTest {

    private static final String CLIENT_IBAN = "NL10SHOP0000000101";
    private static final String LANDLORD_IBAN = "NL80SHOP0000000102";
    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";

    private Clock clock;
    private IncomeProposalService proposals;
    private IncomeService income;
    private TransferService transfers;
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
        clock = new FixedDay(LocalDate.of(2026, 12, 20));
        accounts = new AccountService(jdbc, clock);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        transactions = new TransactionService(jdbc, clock, manager);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        proposals = new IncomeProposalService(jdbc, clock, accounts, manager);
        transfers = new TransferService(jdbc, clock, manager);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private long pay(Account account, String day, long cents, TransactionStatus status, String name, String iban) {
        String reference = "REF-" + references++;
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", name, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        transfers.recognise();
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long receive(String day, long cents, String name, String iban) {
        return pay(everyday, day, cents, TransactionStatus.BOOKED, name, iban);
    }

    private void monthly(int fromMonth, int toMonth, int day, long cents, String name, String iban) {
        for (int month = fromMonth; month <= toMonth; month++) {
            receive(String.format("2026-%02d-%02d", month, day), cents, name, iban);
        }
    }

    private List<String> summary() {
        return proposals.proposals().stream().map(p -> p.name() + ":" + p.rhythm().code() + ":" + p.amount().format()).toList();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(IncomeException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private Map<String, Integer> ownerTables() {
        return List.of("income_source", "income_expected", "income_choice", "income_rejection", "transactions").stream()
                .collect(Collectors.toMap(t -> t, t -> jdbc.sql("select count(*) from " + t).query(Integer.class).single()));
    }

    // ----- what is proposed

    @Test
    void threeMonthlyPaymentsOfOnePayerGiveOneMonthlyProposalWithTheNewestAmountAndDate() {
        receive("2026-10-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);

        assertThat(proposals.detect()).isEqualTo(1);

        IncomeProposal proposal = proposals.proposals().getFirst();
        assertThat(summary()).containsExactly("Example Client BV:monthly:€100.00");
        assertThat(proposal.charges()).isEqualTo(3);
        assertThat(proposal.firstDue()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(proposal.latestBooked()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(proposal.counterpartyIban()).isEqualTo(CLIENT_IBAN);
        assertThat(proposals.charges().get(proposal.id())).extracting(IncomeProposalCharge::bookingDate)
                .containsExactly(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 2), LocalDate.of(2026, 10, 2));
    }

    @Test
    void twoMonthlyPaymentsGiveNoProposalButTwoPaymentsAYearApartGiveAYearlyOne() {
        receive("2026-11-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2025-12-15", 5000, "Example Landlord", LANDLORD_IBAN);
        receive("2026-12-14", 5000, "Example Landlord", LANDLORD_IBAN);

        proposals.detect();

        assertThat(summary()).containsExactly("Example Landlord:yearly:€50.00");
    }

    @Test
    void aPayerWithoutAnIbanIsGroupedByTheNormalisedDeliveredNameAndStoredWithoutAnIban() {
        receive("2026-10-02", 10000, "Example  Client BV", null);
        receive("2026-11-02", 10000, "example client bv", null);
        receive("2026-12-02", 10000, "Example Client BV", null);

        proposals.detect();

        assertThat(summary()).containsExactly("Example Client BV:monthly:€100.00");
        assertThat(proposals.proposals().getFirst().counterpartyIban()).isNull();
    }

    @Test
    void aPaymentEightDaysOffEndsTheRunAndSevenDaysJoins() {
        receive("2026-10-18", 10000, "Example Client BV", CLIENT_IBAN); // 7 days before the date a month before the next: joins
        receive("2026-11-25", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-25", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-09-17", 10000, "Example Landlord", LANDLORD_IBAN); // 8 days before: ends the run
        receive("2026-10-25", 10000, "Example Landlord", LANDLORD_IBAN);
        receive("2026-11-25", 10000, "Example Landlord", LANDLORD_IBAN);
        receive("2026-12-25", 10000, "Example Landlord", LANDLORD_IBAN);

        proposals.detect();

        assertThat(proposals.proposals()).extracting(IncomeProposal::name, IncomeProposal::charges)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("Example Client BV", 3),
                        org.assertj.core.groups.Tuple.tuple("Example Landlord", 3));
    }

    @Test
    void anAmountBeyondATenthOfTheNewestEndsTheRun() {
        receive("2026-09-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-10-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-02", 11500, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-02", 11500, "Example Client BV", CLIENT_IBAN);

        proposals.detect();

        // 11.50 twice, and the two older ones are too far from it: no run, so no repeating proposal. Since #530 four months of paying are an
        // irregular proposal instead, at the lower middle of the monthly totals 100.00, 100.00, 115.00 and 115.00.
        assertThat(proposals.proposals()).extracting(IncomeProposal::kind, p -> p.amount().cents())
                .containsExactly(org.assertj.core.groups.Tuple.tuple(IncomeKind.IRREGULAR, 10000L));
    }

    @Test
    void aGroupThatStoppedMoreThanARhythmAndAWindowAgoIsNotProposed() {
        receive("2026-06-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-07-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-08-02", 10000, "Example Client BV", CLIENT_IBAN);

        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void outgoingPendingTransferBusinessBookkeepingAndChosenRowsNeverTakePart() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        Account bookkeeping = accounts.addManual("Bookkeeping", Scope.PRIVATE, Kind.CURRENT, null);
        jdbc.sql("update account set source = 'bookkeeping' where id = ?").param(bookkeeping.id()).update();
        for (int month = 10; month <= 12; month++) {
            String day = String.format("2026-%02d-02", month);
            pay(everyday, day, -10000, TransactionStatus.BOOKED, "Example Energy", LANDLORD_IBAN); // outgoing
            pay(everyday, day, 10000, TransactionStatus.PENDING, "Example Telecom", "NL53SHOP0000000103"); // pending
            pay(business, day, 10000, TransactionStatus.BOOKED, "Example Client BV", CLIENT_IBAN); // business
            pay(bookkeeping, day, 10000, TransactionStatus.BOOKED, "Example Insurance", "NL10SHOP0000000104"); // bookkeeping
            pay(everyday, day, 10000, TransactionStatus.BOOKED, "Sam Voorbeeld savings", SAVINGS_IBAN); // a transfer to own savings
            long chosen = receive(day, 10000, "Robin Example", "NL10SHOP0000000105"); // decided by the owner
            income.unlink(chosen);
        }

        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void aPaymentOnAnArchivedPrivateAccountTakesPart() {
        Account old = accounts.addManual("Old current", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        pay(old, "2026-10-02", 10000, TransactionStatus.BOOKED, "Example Client BV", CLIENT_IBAN);
        pay(old, "2026-11-02", 10000, TransactionStatus.BOOKED, "Example Client BV", CLIENT_IBAN);
        pay(old, "2026-12-02", 10000, TransactionStatus.BOOKED, "Example Client BV", CLIENT_IBAN);
        accounts.archive(old.id());

        proposals.detect();

        assertThat(summary()).containsExactly("Example Client BV:monthly:€100.00");
    }

    // ----- what hides a proposal

    private void clientPaysThreeTimes() {
        receive("2026-10-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);
    }

    @Test
    void aPayerThatASourceAlreadyHasIsNotProposedAndCreatingTheSourceHidesAnOpenProposalAtOnce() {
        clientPaysThreeTimes();
        proposals.detect();
        assertThat(summary()).hasSize(1);

        income.create("Contract", IncomeKind.REPEATING, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 2), null,
                "Example Client BV", CLIENT_IBAN);

        assertThat(proposals.proposals()).isEmpty();
        proposals.detect();
        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void aSourceWithoutAnIbanHidesTheProposalOfItsNameAndASourceWithoutAPayerHidesNothing() {
        receive("2026-10-02", 10000, "Example Client BV", null);
        receive("2026-11-02", 10000, "Example Client BV", null);
        receive("2026-12-02", 10000, "Example Client BV", null);
        income.create("Handmade", IncomeKind.IRREGULAR, null, null, null, null, "", "");
        proposals.detect();
        assertThat(summary()).hasSize(1);

        income.create("Contract", IncomeKind.REPEATING, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 2), null,
                "example client bv", "");

        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void aRejectedProposalStaysGoneAfterDetectionAndAnAmountBeyondTheToleranceIsProposedAgain() {
        clientPaysThreeTimes();
        proposals.detect();
        long id = proposals.proposals().getFirst().id();

        proposals.reject(id);

        assertThat(proposals.proposals()).isEmpty();
        assertThat(proposals.rejections()).singleElement().satisfies(r -> {
            assertThat(r.name()).isEqualTo("Example Client BV");
            assertThat(r.amount()).isEqualTo(Money.parse("100.00"));
        });
        proposals.detect();
        assertThat(proposals.proposals()).isEmpty();

        receive("2027-01-02", 11500, "Example Client BV", CLIENT_IBAN);
        receive("2027-02-02", 11500, "Example Client BV", CLIENT_IBAN);
        receive("2027-03-02", 11500, "Example Client BV", CLIENT_IBAN);
        ((FixedDay) clock).set(LocalDate.of(2027, 3, 28));
        proposals.detect();

        assertThat(summary()).containsExactly("Example Client BV:monthly:€115.00");
        assertThat(proposals.rejections()).hasSize(1);
    }

    @Test
    void undoingARejectionDeletesItAndBringsTheProposalBackAtOnce() {
        clientPaysThreeTimes();
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        proposals.detect();
        long rejection = proposals.rejections().getFirst().id();

        proposals.undoRejection(rejection);

        assertThat(proposals.rejections()).isEmpty();
        assertThat(summary()).containsExactly("Example Client BV:monthly:€100.00");
    }

    @Test
    void undoingARejectionThatDoesNotExistAndRejectingAClosedProposalAreRefused() {
        refuse(Reason.REJECTION_NOT_FOUND, () -> proposals.undoRejection(99));
        refuse(Reason.PROPOSAL_NOT_OPEN, () -> proposals.reject(99));
        assertThat(proposals.open(99)).isEmpty();
    }

    // ----- what detection writes

    @Test
    void detectingTwiceStoresTheSameRowsWithTheSameIdsAndChangesNoTableOfTheOwner() {
        clientPaysThreeTimes();
        income.create("Other", IncomeKind.IRREGULAR, null, null, null, null, "", "");
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        receive("2026-10-02", 20000, "Example Landlord", LANDLORD_IBAN);
        receive("2026-11-02", 20000, "Example Landlord", LANDLORD_IBAN);
        receive("2026-12-02", 20000, "Example Landlord", LANDLORD_IBAN);
        proposals.detect();
        long id = proposals.proposals().getFirst().id();
        Map<String, Integer> owner = ownerTables();

        proposals.detect();

        assertThat(ownerTables()).isEqualTo(owner);
        assertThat(proposals.proposals()).extracting(IncomeProposal::id).containsExactly(id);
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isEqualTo(1); // the rejected one is not stored
        assertThat(jdbc.sql("select count(*) from income_proposal_charge").query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    void aProposalWhoseRunEndedIsRemovedByTheNextDetection() {
        clientPaysThreeTimes();
        proposals.detect();
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isEqualTo(1);

        ((FixedDay) clock).set(LocalDate.of(2027, 6, 1));
        proposals.detect();

        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from income_proposal_charge").query(Integer.class).single()).isZero();
    }

    @Test
    void aProposalChangesNoFigureOfTheIncomePage() {
        clientPaysThreeTimes();
        IncomeMonth before = income.month(YearMonth.of(2026, 12));

        proposals.detect();

        IncomeMonth after = income.month(YearMonth.of(2026, 12));
        assertThat(after.allIncome()).isEqualTo(before.allIncome());
        assertThat(after.expectedTotal()).isEqualTo(before.expectedTotal());
        assertThat(after.receivedFromSources()).isEqualTo(before.receivedFromSources());
        assertThat(after.otherTotal()).isEqualTo(before.otherTotal());
    }

    // ----- an irregular proposal (issue #530)

    private List<String> kinds() {
        return proposals.proposals().stream().map(p -> p.name() + ":" + p.kind().code() + ":" + p.amount().format()).toList();
    }

    /** Payments of 12.34, 1,234.56 and 100.00 in the last three months: no rhythm, the typical month is 100.00. */
    private void irregularClient(String name, String iban) {
        receive("2026-10-05", 1234, name, iban);
        receive("2026-11-14", 123456, name, iban);
        receive("2026-12-03", 10000, name, iban);
    }

    @Test
    void aPayerOfSeveralRecentMonthsOnNoRhythmIsProposedAsIrregularWithTheMedianMonth() {
        irregularClient("Example Client BV", CLIENT_IBAN);

        assertThat(proposals.detect()).isEqualTo(1);

        IncomeProposal proposal = proposals.proposals().getFirst();
        assertThat(kinds()).containsExactly("Example Client BV:irregular:€100.00");
        assertThat(proposal.rhythm()).isNull();
        assertThat(proposal.firstDue()).isNull();
        assertThat(proposal.latestBooked()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(proposal.charges()).isEqualTo(3);
        assertThat(proposals.charges().get(proposal.id())).extracting(IncomeProposalCharge::bookingDate)
                .containsExactly(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 11, 14), LocalDate.of(2026, 10, 5));
    }

    @Test
    void aPayerWithARhythmStaysARepeatingProposalAndIsNotProposedTwice() {
        monthly(10, 12, 2, 10000, "Example Client BV", CLIENT_IBAN);

        proposals.detect();

        assertThat(kinds()).containsExactly("Example Client BV:repeating:€100.00");
        assertThat(proposals.proposals().getFirst().rhythm()).isEqualTo(Rhythm.MONTHLY);
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void twoMonthsOrAPayerThatHasStoppedGiveNoIrregularProposal() {
        receive("2026-11-14", 123456, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-03", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-04-05", 1234, "Example Landlord", LANDLORD_IBAN);
        receive("2026-05-14", 123456, "Example Landlord", LANDLORD_IBAN);
        receive("2026-08-03", 10000, "Example Landlord", LANDLORD_IBAN);

        assertThat(proposals.detect()).isZero();
    }

    @Test
    void anIncomeSourceOfEitherKindHidesAnIrregularProposalByIbanOrByNameWithoutAnIban() {
        irregularClient("Example Client BV", CLIENT_IBAN);
        irregularClient("Alex Sample", null);
        proposals.detect();
        assertThat(proposals.proposals()).hasSize(2);

        income.create("Contract", IncomeKind.REPEATING, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 3), null, null, CLIENT_IBAN);
        income.create("Extras", IncomeKind.IRREGULAR, null, null, null, null, "alex  SAMPLE", null);

        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void aRejectionHidesAnIrregularProposalWhileTheMedianStaysCloseAndItComesBackWhenItMovesAway() {
        irregularClient("Example Client BV", CLIENT_IBAN);
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        assertThat(proposals.proposals()).isEmpty();

        // November now totals 2,234.56 and December 1,000.00: the median moves far beyond the tolerance of 100.00.
        receive("2026-12-10", 90000, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-20", 100000, "Example Client BV", CLIENT_IBAN);
        proposals.detect();

        assertThat(kinds()).containsExactly("Example Client BV:irregular:€1,000.00");
        assertThat(jdbc.sql("select count(*) from income_rejection").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void rowsTheOwnerDecidedAboutAndPendingRowsNeverTakePartInAnIrregularProposal() {
        long first = receive("2026-10-05", 1234, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-14", 123456, "Example Client BV", CLIENT_IBAN);
        pay(everyday, "2026-12-03", 10000, TransactionStatus.PENDING, "Example Client BV", CLIENT_IBAN);
        long source = income.create("Other", IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        income.link(first, source, YearMonth.of(2026, 10));

        assertThat(proposals.detect()).as("one month decided, one pending: one month left").isZero();
    }

    @Test
    void detectingTwiceStoresTheSameIrregularRowsAndTouchesNoTableOfTheOwner() {
        irregularClient("Example Client BV", CLIENT_IBAN);
        Map<String, Integer> before = ownerTables();

        proposals.detect();
        long id = proposals.proposals().getFirst().id();
        proposals.detect();

        assertThat(proposals.proposals().getFirst().id()).isEqualTo(id);
        assertThat(jdbc.sql("select count(*) from income_proposal_charge").query(Integer.class).single()).isEqualTo(3);
        assertThat(ownerTables()).isEqualTo(before);
    }

    // ----- categorised or split rows are refunds, not income (issue #677, rule 1 of #120)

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
    void monthlyRowsWithACategoryAreARefundAndGiveNoProposal() {
        for (String day : List.of("2026-10-02", "2026-11-02", "2026-12-02")) {
            categorise(receive(day, 10000, "Corner Grocery", SAVINGS_IBAN), "Groceries");
        }

        assertThat(proposals.detect()).isZero();
        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void monthlyRowsWithASplitAreARefundAndGiveNoProposal() {
        for (String day : List.of("2026-10-02", "2026-11-02", "2026-12-02")) {
            split(receive(day, 10000, "Corner Grocery", SAVINGS_IBAN), 10000, "Groceries", "Shopping");
        }

        assertThat(proposals.detect()).isZero();
    }

    @Test
    void monthlyRowsWithACategoryFromARuleAreARefundToo() {
        for (String day : List.of("2026-10-02", "2026-11-02", "2026-12-02")) {
            long id = receive(day, 10000, "Corner Grocery", SAVINGS_IBAN);
            jdbc.sql("update transactions set rule_category_id = (select id from category where name = 'Groceries') where id = ?").param(id)
                    .update();
        }

        assertThat(proposals.detect()).isZero();
    }

    @Test
    void aCategorisedRowLeavesTheRunSoTheOthersAloneAreTooFewButAnUncategorisedPayerIsStillProposed() {
        long middle = receive("2026-11-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-10-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);
        monthly(10, 12, 5, 20000, "Example Landlord", LANDLORD_IBAN);
        categorise(middle, "Groceries");

        proposals.detect();

        assertThat(summary()).containsExactly("Example Landlord:monthly:€200.00");
    }

    @Test
    void aProposalAlreadyShownDisappearsAtTheNextDetectionWithoutBeingRejected() {
        long newest = receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-11-02", 10000, "Example Client BV", CLIENT_IBAN);
        receive("2026-10-02", 10000, "Example Client BV", CLIENT_IBAN);
        proposals.detect();
        assertThat(summary()).containsExactly("Example Client BV:monthly:€100.00");

        categorise(newest, "Groceries");
        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
        assertThat(proposals.rejections()).as("it was not rejected: the owner's list is untouched").isEmpty();
        assertThat(jdbc.sql("select count(*) from income_proposal_charge").query(Integer.class).single()).isZero();
    }

    @Test
    void aConfirmedSourceKeepsCountingItsCategorisedRowsAsIncome() {
        IncomeSource source = income.create("Client", IncomeKind.REPEATING, Money.eur(10000), Rhythm.MONTHLY, LocalDate.of(2026, 12, 2), null,
                "Example Client BV", CLIENT_IBAN);
        long row = receive("2026-12-02", 10000, "Example Client BV", CLIENT_IBAN);
        categorise(row, "Groceries");

        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
        assertThat(income.month(YearMonth.of(2026, 12)).sources()).filteredOn(m -> m.source().id() == source.id())
                .singleElement().satisfies(m -> assertThat(m.received()).isEqualTo(Money.eur(10000)));
    }

    private static final class FixedDay extends Clock {
        private volatile Instant now;

        FixedDay(LocalDate day) {
            set(day);
        }

        void set(LocalDate day) {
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
}
