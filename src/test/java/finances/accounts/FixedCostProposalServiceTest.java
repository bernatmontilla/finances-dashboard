package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.FixedCostException.Reason;
import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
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

/** Proposing fixed costs from repeating transactions on a real, migrated SQLite file, without the web layer. Fictional data only. */
class FixedCostProposalServiceTest {

    private static final String TELECOM_IBAN = "NL80SHOP0000000102";
    private static final String GYM_IBAN = "NL10SHOP0000000101";
    private static final String INSURANCE_IBAN = "NL53SHOP0000000103";
    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";

    private Clock clock;
    private FixedCostProposalService proposals;
    private FixedCostService fixedCosts;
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
        fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
        proposals = new FixedCostProposalService(jdbc, clock, accounts, manager);
        transfers = new TransferService(jdbc, clock, manager);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private long pay(Account account, String day, long cents, TransactionStatus status, String name, String iban) {
        String reference = "REF-" + references++;
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", name, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        // A sync and an import recognise the transfers between own accounts before they look for fixed costs (issue #96).
        transfers.recognise();
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private void charge(String day, long cents, String name, String iban) {
        pay(everyday, day, cents, TransactionStatus.BOOKED, name, iban);
    }

    private void monthly(int fromMonth, int toMonth, int day, long cents, String name, String iban) {
        for (int month = fromMonth; month <= toMonth; month++) {
            charge(String.format("2026-%02d-%02d", month, day), cents, name, iban);
        }
    }

    /** The fictional year: monthly, quarterly and yearly charges, weekly groceries and a transfer to the owner's own savings account. */
    private void theFictionalYear() {
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        monthly(1, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        monthly(1, 5, 5, -3000, "Example Gym", GYM_IBAN);
        charge("2026-06-05", -3100, "Example Gym", GYM_IBAN);
        monthly(7, 12, 5, -3000, "Example Gym", GYM_IBAN);
        for (String day : new String[] {"2026-01-10", "2026-04-10", "2026-07-10", "2026-10-10"}) {
            charge(day, -6000, "Example Insurance", INSURANCE_IBAN);
        }
        charge("2025-12-15", -10000, "Example Energy", null);
        charge("2026-12-14", -10000, "Example Energy", null);
        LocalDate saturday = LocalDate.of(2026, 1, 3);
        long cents = 1234;
        while (saturday.isBefore(LocalDate.of(2026, 12, 20))) {
            charge(saturday.toString(), -cents, "Corner Grocery", null);
            cents = cents == 1234 ? 2345 : 1234;
            saturday = saturday.plusWeeks(1);
        }
        monthly(1, 12, 25, -10000, "Sam Voorbeeld savings", SAVINGS_IBAN);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private List<String> summary() {
        return proposals.proposals().stream().map(p -> p.name() + ":" + p.rhythm().code() + ":" + p.amount().format()).toList();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FixedCostException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private Map<String, Integer> ownerTables() {
        return List.of("fixed_cost", "fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_match", "fixed_cost_skipped", "fixed_cost_price_kept",
                "fixed_cost_rejection", "transactions").stream().collect(Collectors.toMap(t -> t,
                        t -> jdbc.sql("select count(*) from " + t).query(Integer.class).single()));
    }

    // ----- the fictional year

    @Test
    void theFictionalYearGivesTheFourProposalsAndNeitherTheGroceriesNorTheTransferToOwnSavings() {
        theFictionalYear();

        assertThat(proposals.detect()).isEqualTo(4);

        assertThat(summary()).containsExactlyInAnyOrder("Example Telecom:monthly:€20.00", "Example Gym:monthly:€30.00",
                "Example Insurance:quarterly:€60.00", "Example Energy:yearly:€100.00");
        FixedCostProposal telecom = proposals.proposals().stream().filter(p -> p.name().equals("Example Telecom")).findFirst().orElseThrow();
        assertThat(telecom.charges()).isEqualTo(12);
        assertThat(telecom.latestBooked()).isEqualTo(LocalDate.of(2026, 12, 3));
        // Issue #182: a confirmed proposal starts at its oldest charge, so the whole run is linked.
        assertThat(telecom.firstDue()).isEqualTo(LocalDate.of(2026, 1, 3));
        assertThat(telecom.counterpartyIban()).isEqualTo(TELECOM_IBAN);
        assertThat(telecom.scope()).isEqualTo(Scope.PRIVATE);
        FixedCostProposal energy = proposals.proposals().stream().filter(p -> p.name().equals("Example Energy")).findFirst().orElseThrow();
        assertThat(energy.counterpartyIban()).isNull();
        assertThat(energy.counterpartyName()).isEqualTo("Example Energy");
    }

    @Test
    void aStoredProposalIsRewrittenToTheOldestChargeByTheNextDetection() {
        theFictionalYear();
        proposals.detect();
        FixedCostProposal before = proposals.proposals().stream().filter(p -> p.name().equals("Example Telecom")).findFirst().orElseThrow();
        jdbc.sql("update fixed_cost_proposal set first_due = latest_booked where id = ?").param(before.id()).update();
        assertThat(proposals.open(before.id()).orElseThrow().firstDue()).isEqualTo(before.latestBooked());

        proposals.detect();

        FixedCostProposal after = proposals.open(before.id()).orElseThrow();
        assertThat(after.firstDue()).as("the id is kept and first_due is the oldest charge again").isEqualTo(LocalDate.of(2026, 1, 3));
    }

    @Test
    void aRunWhoseBookingDayDriftsIsConfirmedFromAChargeThatLeavesTheNewestOneLinked() {
        clockAt("2026-05-20");
        charge("2026-03-03", -2000, "Example Telecom", TELECOM_IBAN);
        charge("2026-04-09", -2000, "Example Telecom", TELECOM_IBAN);
        charge("2026-05-15", -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        FixedCostProposal proposal = proposals.proposals().stream().findFirst().orElseThrow();

        assertThat(proposal.charges()).isEqualTo(3);
        assertThat(proposal.firstDue()).as("not 03-03: May would be expected on 05-03, 12 days from the booking").isEqualTo(LocalDate.of(2026, 4, 9));

        fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, proposal.firstDue(), null, TELECOM_IBAN, null);

        assertThat(jdbc.sql("select month from fixed_cost_match order by month").query(String.class).list()).contains("2026-05");
    }

    @Test
    void aMonthAtAnotherPriceWithinATenthDoesNotBreakTheRunAndTheNewestAmountIsProposed() {
        monthly(8, 10, 5, -3000, "Example Gym", GYM_IBAN);
        charge("2026-11-05", -3100, "Example Gym", GYM_IBAN);
        charge("2026-12-05", -3000, "Example Gym", GYM_IBAN);
        proposals.detect();
        assertThat(summary()).containsExactly("Example Gym:monthly:€30.00");
    }

    @Test
    void detectingTwiceStoresTheSameRowsWithTheSameIdsAndWritesNothingOfTheOwner() {
        theFictionalYear();
        proposals.detect();
        Map<String, Integer> before = ownerTables();
        List<Long> ids = proposals.proposals().stream().map(FixedCostProposal::id).sorted().toList();
        int charges = jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single();

        proposals.detect();

        assertThat(proposals.proposals().stream().map(FixedCostProposal::id).sorted().toList()).isEqualTo(ids);
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single()).isEqualTo(charges);
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single()).isEqualTo(4);
        assertThat(ownerTables()).isEqualTo(before);
    }

    @Test
    void aProposalThatIsNoLongerFoundIsRemovedWithItsCharges() {
        monthly(9, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        assertThat(proposals.proposals()).hasSize(1);

        clockAt("2027-03-01");
        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single()).isZero();
    }

    // ----- what detection reads

    @Test
    void pendingIncomeOldAndPaymentsToOwnAccountsAreIgnoredAndArchivedAccountsCount() {
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            pay(everyday, day, -2000, TransactionStatus.PENDING, "Example Telecom", TELECOM_IBAN);
            pay(everyday, day, 2000, TransactionStatus.BOOKED, "Example Client BV", "NL67XMPL0000000004");
        }
        for (String day : new String[] {"2024-10-03", "2024-11-03", "2024-12-03"}) {
            charge(day, -2000, "Example Gym", GYM_IBAN);
        }
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        accounts.archive(savings.id());
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            charge(day, -5000, "Sam Voorbeeld", SAVINGS_IBAN.toLowerCase());
        }
        proposals.detect();
        assertThat(summary()).isEmpty();

        Account old = accounts.addManual("Old everyday", Scope.PRIVATE, Kind.CURRENT, null);
        for (String day : new String[] {"2026-10-05", "2026-11-05", "2026-12-05"}) {
            pay(old, day, -1500, TransactionStatus.BOOKED, "Example Insurance", INSURANCE_IBAN);
        }
        accounts.archive(old.id());
        proposals.detect();
        assertThat(summary()).containsExactly("Example Insurance:monthly:€15.00");
    }

    @Test
    void theSameCounterpartyOnAPrivateAndABusinessAccountGivesTwoProposals() {
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            charge(day, -2000, "Example Telecom", TELECOM_IBAN);
            pay(business, day, -2000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        }
        proposals.detect();

        assertThat(proposals.proposals()).extracting(FixedCostProposal::scope).containsExactly(Scope.PRIVATE, Scope.BUSINESS);
    }

    @Test
    void aChargeWithNeitherAnIbanNorANameHasNoCounterpartyAndIsLeftOut() {
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            charge(day, -2000, null, null);
        }
        proposals.detect();
        assertThat(proposals.proposals()).isEmpty();
    }

    // ----- the charges of a proposal (issue #74)

    @Test
    void aProposalsChargesAreListedNewestFirstWithDateAmountAndAccountAndFollowTheTransactionAsItIsNow() {
        long first = pay(everyday, "2026-10-03", -1234, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        long second = pay(everyday, "2026-11-03", -1234, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        long third = pay(everyday, "2026-12-03", -1234, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        long id = proposals.proposals().getFirst().id();

        assertThat(proposals.charges().get(id)).extracting(FixedCostProposalCharge::transactionId).containsExactly(third, second, first);
        assertThat(proposals.charges().get(id)).extracting(FixedCostProposalCharge::bookingDate)
                .containsExactly(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 10, 3));
        assertThat(proposals.charges().get(id)).extracting(c -> c.amount().format()).containsOnly("€12.34");
        assertThat(proposals.charges().get(id)).extracting(FixedCostProposalCharge::accountName).containsOnly("Everyday");

        jdbc.sql("update transactions set amount_cents = -1250 where id = ?").param(third).update();
        assertThat(proposals.charges().get(id).getFirst().amount().format()).isEqualTo("€12.50");
    }

    @Test
    void theChargesOfARejectedOrOwnedProposalAreNotListed() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        monthly(10, 12, 5, -3000, "Example Gym", GYM_IBAN);
        proposals.detect();
        assertThat(proposals.charges()).hasSize(2);

        long telecom = proposals.proposals().stream().filter(p -> p.name().equals("Example Telecom")).findFirst().orElseThrow().id();
        long gym = proposals.proposals().stream().filter(p -> p.name().equals("Example Gym")).findFirst().orElseThrow().id();
        proposals.reject(telecom);
        fixedCosts.create("Gym", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 5), null, GYM_IBAN, null);

        assertThat(proposals.charges()).doesNotContainKeys(telecom, gym).isEmpty();
    }

    @Test
    void chargesOnAnArchivedAccountAreListedWithItsNameAndTwoScopesKeepTheirOwnCharges() {
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            charge(day, -2000, "Example Telecom", TELECOM_IBAN);
            pay(business, day, -2000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        }
        accounts.archive(business.id());
        proposals.detect();
        Map<Long, List<FixedCostProposalCharge>> charges = proposals.charges();
        List<FixedCostProposal> open = proposals.proposals();

        assertThat(open).extracting(FixedCostProposal::scope).containsExactly(Scope.PRIVATE, Scope.BUSINESS);
        assertThat(charges.get(open.get(0).id())).hasSize(3).extracting(FixedCostProposalCharge::accountName).containsOnly("Everyday");
        assertThat(charges.get(open.get(1).id())).hasSize(3).extracting(FixedCostProposalCharge::accountName).containsOnly("Business");
    }

    @Test
    void readingTheChargesChangesNoRow() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        Map<String, Integer> before = ownerTables();
        int stored = jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single();

        proposals.charges();
        proposals.charges();

        assertThat(ownerTables()).isEqualTo(before);
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single()).isEqualTo(stored);
    }

    // ----- the proposed account (issue #73)

    private long onlyProposal() {
        return proposals.proposals().getFirst().id();
    }

    @Test
    void theAccountOfChargesAllOnOneAccountInUseIsProposed() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();

        assertThat(proposals.proposedAccount(onlyProposal())).contains(everyday.id());
    }

    @Test
    void chargesSplitAcrossTwoAccountsProposeNoAccount() {
        Account joint = accounts.addManual("Joint", Scope.PRIVATE, Kind.CURRENT, null);
        pay(everyday, "2026-10-03", -2000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        pay(joint, "2026-11-03", -2000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        pay(joint, "2026-12-03", -2000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN);
        proposals.detect();

        assertThat(proposals.proposedAccount(onlyProposal())).isEmpty();
    }

    @Test
    void chargesOnAnArchivedAccountProposeNoAccount() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        long id = onlyProposal();
        accounts.archive(everyday.id());

        assertThat(proposals.proposedAccount(id)).isEmpty();
    }

    @Test
    void aProposalThatIsNotOpenProposesNoAccount() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        long id = onlyProposal();

        assertThat(proposals.proposedAccount(4711)).isEmpty();
        proposals.reject(id);
        assertThat(proposals.proposedAccount(id)).isEmpty();
    }

    @Test
    void readingTheProposedAccountChangesNoRow() {
        monthly(10, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        Map<String, Integer> before = ownerTables();
        int stored = jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single();
        int charges = jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single();

        proposals.proposedAccount(onlyProposal());

        assertThat(ownerTables()).isEqualTo(before);
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single()).isEqualTo(stored);
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_charge").query(Integer.class).single()).isEqualTo(charges);
    }

    // ----- what is never proposed

    @Test
    void aCounterpartyThatHasAFixedCostOfTheScopeIsNeverProposedWhateverItsStateAndCreatingOneHidesTheProposalAtOnce() {
        theFictionalYear();
        proposals.detect();
        assertThat(proposals.proposals()).hasSize(4);

        fixedCosts.create("Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 3), null, TELECOM_IBAN, null);
        assertThat(summary()).as("hidden at once, without a new detect()").hasSize(3).noneMatch(s -> s.contains("Telecom"));

        FixedCost gym = fixedCosts.create("Gym", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 5), "example  GYM", null, null);
        fixedCosts.pause(gym.id());
        FixedCost insurance = fixedCosts.create("Insurance", Scope.PRIVATE, eur("60.00"), Rhythm.QUARTERLY, LocalDate.of(2026, 10, 10), null,
                INSURANCE_IBAN.toLowerCase(), null);
        fixedCosts.end(insurance.id(), LocalDate.of(2026, 12, 1));
        proposals.detect();

        assertThat(summary()).containsExactly("Example Energy:yearly:€100.00");
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aFixedCostOfTheOtherScopeDoesNotHideAProposal() {
        monthly(8, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        fixedCosts.create("Telecom", Scope.BUSINESS, eur("20.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 3), null, TELECOM_IBAN, null);

        assertThat(proposals.proposals()).hasSize(1);
    }

    // ----- rejections

    @Test
    void aRejectedProposalIsNotProposedAgainAfterDetectionButAPriceChangeBeyondTheToleranceProposesItAgain() {
        monthly(8, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        long id = proposals.proposals().getFirst().id();

        proposals.reject(id);

        assertThat(proposals.proposals()).isEmpty();
        proposals.detect();
        proposals.detect();
        assertThat(proposals.proposals()).isEmpty();
        assertThat(proposals.rejections()).singleElement().satisfies(r -> {
            assertThat(r.name()).isEqualTo("Example Telecom");
            assertThat(r.amount()).isEqualTo(eur("20.00"));
            assertThat(r.counterpartyIban()).isEqualTo(TELECOM_IBAN);
        });

        for (String day : new String[] {"2027-01-03", "2027-02-03", "2027-03-03"}) {
            clockAt(day);
            charge(day, -2200, "Example Telecom", TELECOM_IBAN);
        }
        proposals.detect();
        assertThat(proposals.proposals()).as("2.00 more is exactly a tenth: still rejected").isEmpty();

        clockAt("2027-04-03");
        charge("2027-04-03", -2201, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        assertThat(proposals.proposals()).as("one cent more than a tenth of the rejected amount").hasSize(1);
        assertThat(proposals.rejections()).hasSize(1);
    }

    @Test
    void undoingARejectionBringsTheProposalBackAndAnUnknownRejectionIsRefused() {
        monthly(8, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        long rejection = proposals.rejections().getFirst().id();

        proposals.undoRejection(rejection);

        assertThat(proposals.rejections()).isEmpty();
        assertThat(summary()).containsExactly("Example Telecom:monthly:€20.00");
        refuse(Reason.REJECTION_NOT_FOUND, () -> proposals.undoRejection(rejection));
        refuse(Reason.REJECTION_NOT_FOUND, () -> proposals.undoRejection(4711));
    }

    @Test
    void aFailingDetectionAfterAnUndoDoesNotFailTheUndo() {
        monthly(8, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        long rejection = proposals.rejections().getFirst().id();
        jdbc.sql("drop table fixed_cost_proposal_charge").update();
        jdbc.sql("drop table fixed_cost_proposal").update();

        proposals.undoRejection(rejection);

        assertThat(proposals.rejections()).isEmpty();
    }

    @Test
    void aProposalThatIsNotOpenCannotBeRejectedAndIsNotFound() {
        monthly(8, 12, 3, -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        long id = proposals.proposals().getFirst().id();
        fixedCosts.create("Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 3), null, TELECOM_IBAN, null);

        assertThat(proposals.open(id)).isEmpty();
        refuse(Reason.PROPOSAL_NOT_OPEN, () -> proposals.reject(id));
        refuse(Reason.PROPOSAL_NOT_OPEN, () -> proposals.reject(4711));
        assertThat(proposals.rejections()).isEmpty();
    }

    @Test
    void aRejectionByNameIsNotLostWhenTheChargesChangeTheirCase() {
        for (String day : new String[] {"2026-10-03", "2026-11-03", "2026-12-03"}) {
            charge(day, -2000, "Example  Energy", null);
        }
        proposals.detect();
        proposals.reject(proposals.proposals().getFirst().id());
        charge("2027-01-03", -2000, "EXAMPLE ENERGY", null);
        clockAt("2027-01-04");

        proposals.detect();

        assertThat(proposals.proposals()).isEmpty();
    }

    // ----- the clean counterparty (issue #112)

    private static final String CARD_TEXT = "BEA, Example Pay*Example Gym NR:XX123456, 05.10.26/12:00 Exampletown";

    /** Sets the clean layer of a stored transaction as CleaningService would have written it; a null version means "not derived yet". */
    private void clean(long transactionId, String name, String iban, Integer version) {
        jdbc.sql("update transactions set clean_counterparty = ?, clean_counterparty_iban = ?, clean_version = ? where id = ?")
                .params(name, iban, version, transactionId).update();
    }

    private void monthlyCleaned(int fromMonth, int toMonth, long cents, String delivered, String deliveredIban, String cleanName, String cleanIban) {
        for (int month = fromMonth; month <= toMonth; month++) {
            long id = pay(everyday, String.format("2026-%02d-05", month), cents, TransactionStatus.BOOKED, delivered, deliveredIban);
            clean(id, cleanName, cleanIban, CleanText.VERSION);
        }
    }

    @Test
    void cardChargesWithNoDeliveredCounterpartyAreProposedUnderTheCleanMerchantName() {
        for (int month = 8; month <= 12; month++) {
            transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, month, 5), null, -3000, "EUR",
                    null, null, CARD_TEXT, TransactionStatus.BOOKED, "CARD-" + month, "raw " + month)));
        }
        jdbc.sql("update transactions set clean_counterparty = 'Example Gym', clean_counterparty_iban = null, clean_version = ?")
                .param(CleanText.VERSION).update();

        assertThat(proposals.detect()).isEqualTo(1);

        assertThat(proposals.proposals()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("Example Gym");
            assertThat(p.counterpartyName()).isEqualTo("Example Gym");
            assertThat(p.rhythm()).isEqualTo(Rhythm.MONTHLY);
            assertThat(p.charges()).isEqualTo(5);
        });
    }

    @Test
    void chargesDeliveredAsAProcessorAndAsTheMerchantFormOneProposal() {
        monthlyCleaned(8, 10, -3000, "Example Gym via Example Pay", null, "Example Gym", null);
        monthlyCleaned(11, 12, -3000, "Example Gym", null, "Example Gym", null);

        proposals.detect();

        assertThat(proposals.proposals()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("Example Gym");
            assertThat(p.charges()).isEqualTo(5);
        });
    }

    @Test
    void aRowWhoseIbanIsOnlyInTheTextGroupsWithRowsThatDeliverTheSameIban() {
        monthly(8, 9, 5, -3000, "Example Gym", GYM_IBAN);
        monthlyCleaned(10, 12, -3000, null, null, "Example Gym", GYM_IBAN);

        proposals.detect();

        assertThat(proposals.proposals()).singleElement().satisfies(p -> {
            assertThat(p.counterpartyIban()).isEqualTo(GYM_IBAN);
            assertThat(p.charges()).isEqualTo(5);
        });
    }

    @Test
    void aProposalWhoseCleanValuesEqualTheDeliveredOnesKeepsItsIdWhileOneThatIsReKeyedGetsANewOne() {
        monthlyCleaned(8, 12, -2000, "Example Telecom", TELECOM_IBAN, "Example Telecom", TELECOM_IBAN);
        monthlyCleaned(8, 12, -3000, "Example Gym via Example Pay", null, "Example Gym", null);
        jdbc.sql("update transactions set clean_version = null where counterparty_name like 'Example Gym%'").update();
        proposals.detect();
        Map<String, Long> before = proposals.proposals().stream().collect(Collectors.toMap(FixedCostProposal::name, FixedCostProposal::id));
        assertThat(before).containsOnlyKeys("Example Telecom", "Example Gym via Example Pay");

        jdbc.sql("update transactions set clean_version = ? where counterparty_name like 'Example Gym%'").param(CleanText.VERSION).update();
        proposals.detect();

        Map<String, Long> after = proposals.proposals().stream().collect(Collectors.toMap(FixedCostProposal::name, FixedCostProposal::id));
        assertThat(after).containsOnlyKeys("Example Telecom", "Example Gym");
        assertThat(after.get("Example Telecom")).isEqualTo(before.get("Example Telecom"));
    }

    private void oldRejection(String nameKey, String amount) {
        jdbc.sql("insert into fixed_cost_rejection (scope, counterparty_iban, name_key, name, amount_cents, rejected_at) values (?, null, ?, ?, ?, ?)")
                .params("private", nameKey, nameKey, eur(amount).cents(), "2026-11-01T10:00:00Z").update();
    }

    @Test
    void aRejectionMadeBeforeTheCleanValuesKeyedOnADeliveredNameStillHidesTheProposal() {
        oldRejection("example gym via example pay", "30.00");
        monthlyCleaned(8, 12, -3000, "Example Gym via Example Pay", null, "Example Gym", null);

        proposals.detect();

        assertThat(proposals.proposals()).as("grouped on a clean name that differs from the delivered one").isEmpty();
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single()).isZero();
    }

    @Test
    void aRejectionByDeliveredNameStillHidesAGroupNowKeyedOnAnIbanFoundInTheTextAndAPriceBeyondTheToleranceProposesItAgain() {
        oldRejection("example gym", "30.00");
        monthlyCleaned(8, 12, -3000, "Example Gym", null, "Example Gym", GYM_IBAN);
        proposals.detect();
        assertThat(proposals.proposals()).isEmpty();

        jdbc.sql("delete from fixed_cost_rejection").update();
        oldRejection("example gym", "20.00");
        proposals.detect();
        assertThat(proposals.proposals()).as("a run at a price beyond the tolerance of the rejected one").singleElement()
                .satisfies(p -> assertThat(p.counterpartyIban()).isEqualTo(GYM_IBAN));
    }

    @Test
    void aRejectionWithAnIbanDoesNotHideAGroupWithAnotherIbanButAnOldRejectionHidesTheListedProposalAtOnce() {
        monthlyCleaned(8, 12, -3000, "Example Gym", null, "Example Gym", GYM_IBAN);
        proposals.detect();
        jdbc.sql("insert into fixed_cost_rejection (scope, counterparty_iban, name_key, name, amount_cents, rejected_at) values "
                + "('private', ?, 'example gym', 'Example Gym', 3000, '2026-11-01T10:00:00Z')").param(TELECOM_IBAN).update();
        assertThat(proposals.proposals()).hasSize(1);

        jdbc.sql("delete from fixed_cost_rejection").update();
        oldRejection("example gym", "30.00");
        assertThat(proposals.proposals()).as("hidden when read, without a new detect()").isEmpty();
    }

    @Test
    void aFixedCostCreatedByHandWithTheDeliveredNameHidesAProposalStoredUnderTheCleanNameAtOnce() {
        monthlyCleaned(8, 12, -3000, "Example Gym via Example Pay", null, "Example Gym", null);
        proposals.detect();
        assertThat(proposals.proposals()).singleElement().satisfies(p -> assertThat(p.nameKey()).isEqualTo("example gym"));

        fixedCosts.create("Gym", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, LocalDate.of(2026, 12, 5), "Example Gym via Example Pay", null,
                null);

        assertThat(proposals.proposals()).isEmpty();
    }

    @Test
    void aRowThatIsNotDerivedGroupsOnItsDeliveredFieldsOnlyAndDetectingTwiceChangesNoOwnerTable() {
        monthlyCleaned(8, 12, -3000, "Example Gym", null, "Something Else", GYM_IBAN);
        jdbc.sql("update transactions set clean_version = null").update();
        Map<String, Integer> owner = ownerTables();

        proposals.detect();
        proposals.detect();

        assertThat(proposals.proposals()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("Example Gym");
            assertThat(p.counterpartyIban()).isNull();
        });
        assertThat(ownerTables()).isEqualTo(owner);
    }

    // ----- the clock

    private void clockAt(String day) {
        ((FixedDay) clock).set(LocalDate.parse(day));
    }

    /** A clock the test can move. */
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

    // ----- transfers between own accounts (issue #96)

    @Test
    void threeMonthlyTransfersToOwnSavingsAreNotProposedButTheSamePaymentsTheOwnerCalledNotATransferAre() {
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        monthly(10, 12, 25, -10000, "Sam Voorbeeld savings", SAVINGS_IBAN);

        assertThat(proposals.detect()).isZero();

        for (long id : jdbc.sql("select id from transactions").query(Long.class).list()) {
            transfers.markNotTransfer(id);
        }

        assertThat(proposals.detect()).isEqualTo(1);
        assertThat(summary()).containsExactly("Sam Voorbeeld savings:monthly:€100.00");
    }

    @Test
    void everyStoredProposalAndChargeIsReadEvenWhenAFixedCostHidesIt() {
        long charge = pay(everyday, "2026-11-05", -3000, TransactionStatus.BOOKED, "Example Gym", GYM_IBAN);
        jdbc.sql("""
                insert into fixed_cost_proposal (group_key, scope, name, counterparty_name, counterparty_iban, name_key, amount_cents, currency,
                    rhythm, first_due, latest_booked, detected_at) values ('k', 'private', 'Example Gym', null, ?, 'example gym', 3000, 'EUR',
                    'monthly', '2026-11-05', '2026-11-05', '2026-12-01T08:00:00Z')""").param(GYM_IBAN).update();
        long id = jdbc.sql("select id from fixed_cost_proposal").query(Long.class).single();
        jdbc.sql("insert into fixed_cost_proposal_charge (proposal_id, transaction_id) values (?, ?)").params(id, charge).update();
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(3000), Rhythm.MONTHLY, LocalDate.of(2026, 11, 5), "Example Gym", GYM_IBAN, null);

        assertThat(proposals.proposals()).isEmpty();
        assertThat(proposals.storedProposals()).singleElement().satisfies(p -> {
            assertThat(p.id()).isEqualTo(id);
            assertThat(p.counterpartyName()).isNull();
            assertThat(p.counterpartyIban()).isEqualTo(GYM_IBAN);
            assertThat(p.amount()).isEqualTo(Money.eur(3000));
            assertThat(p.detectedAt()).isEqualTo(java.time.Instant.parse("2026-12-01T08:00:00Z"));
        });
        assertThat(proposals.storedCharges()).containsExactly(new StoredProposalCharge(id, charge));
    }
}
