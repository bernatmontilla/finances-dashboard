package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.FixedCostException.Reason;
import finances.money.Money;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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

/** The owner leaves single charges out of fixed cost proposals (issue #133), on a real, migrated SQLite file. Fictional data only. */
class FixedCostProposalExclusionTest {

    private static final String TELECOM_IBAN = "NL80SHOP0000000102";
    private static final String GYM_IBAN = "NL10SHOP0000000101";

    private FixedCostProposalService proposals;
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
        Clock clock = new FixedDay(LocalDate.of(2026, 12, 20));
        accounts = new AccountService(jdbc, clock);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        transactions = new TransactionService(jdbc, clock, manager);
        proposals = new FixedCostProposalService(jdbc, clock, accounts, manager);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private long charge(String day, long cents, String name, String iban) {
        String reference = "REF-" + references++;
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", name, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    /** Four monthly charges on the 3rd and a charge of the same price on 6 October: the run found takes 6 October for the first one. */
    private long telecomWithAnExtraCharge() {
        charge("2026-09-03", -2000, "Example Telecom", TELECOM_IBAN);
        charge("2026-10-03", -2000, "Example Telecom", TELECOM_IBAN);
        long extra = charge("2026-10-06", -2000, "Example Telecom", TELECOM_IBAN);
        charge("2026-11-03", -2000, "Example Telecom", TELECOM_IBAN);
        charge("2026-12-03", -2000, "Example Telecom", TELECOM_IBAN);
        proposals.detect();
        return extra;
    }

    private FixedCostProposal telecom() {
        return proposals.proposals().stream().filter(p -> p.name().equals("Example Telecom")).findFirst().orElseThrow();
    }

    private List<Long> chargeIds(FixedCostProposal proposal) {
        return proposals.charges().getOrDefault(proposal.id(), List.of()).stream().map(FixedCostProposalCharge::transactionId).toList();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FixedCostException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void anExtraChargeInTheRunIsExcludedAndTheRunIsFoundWithoutIt() {
        long extra = telecomWithAnExtraCharge();
        FixedCostProposal before = telecom();
        assertThat(chargeIds(before)).as("the run takes the extra charge for its first").contains(extra).hasSize(3);
        assertThat(before.firstDue()).isEqualTo(LocalDate.of(2026, 10, 6));

        proposals.exclude(before.id(), extra);

        FixedCostProposal after = telecom();
        assertThat(after.id()).as("the proposal keeps its id").isEqualTo(before.id());
        assertThat(chargeIds(after)).hasSize(4).doesNotContain(extra);
        assertThat(after.firstDue()).isEqualTo(LocalDate.of(2026, 9, 3));
        assertThat(after.amount()).isEqualTo(Money.parse("20.00"));
        assertThat(proposals.storedExclusions()).extracting(StoredExclusion::transactionId).containsExactly(extra);
    }

    @Test
    void excludingTheNewestChargeMakesTheNextOneTheProposalsAmountAndDate() {
        charge("2026-09-18", -2000, "Example Gym", GYM_IBAN);
        charge("2026-10-18", -2000, "Example Gym", GYM_IBAN);
        charge("2026-11-18", -2000, "Example Gym", GYM_IBAN);
        long newest = charge("2026-12-15", -2100, "Example Gym", GYM_IBAN);
        proposals.detect();
        FixedCostProposal before = proposals.proposals().getFirst();
        assertThat(before.latestBooked()).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(before.amount()).isEqualTo(Money.parse("21.00"));

        proposals.exclude(before.id(), newest);

        FixedCostProposal after = proposals.proposals().getFirst();
        assertThat(after.latestBooked()).isEqualTo(LocalDate.of(2026, 11, 18));
        assertThat(after.amount()).isEqualTo(Money.parse("20.00"));
    }

    @Test
    void excludingSoManyChargesThatTheRunIsTooShortRemovesTheProposalAndCountingAgainBringsItBack() {
        long extra = telecomWithAnExtraCharge();
        FixedCostProposal proposal = telecom();
        // Without 6 October the run has four charges (newest first); leaving out the two oldest leaves two: too few for a monthly rhythm.
        proposals.exclude(proposal.id(), extra);
        List<Long> run = chargeIds(telecom());
        proposals.exclude(telecom().id(), run.get(3));
        assertThat(proposals.proposals()).as("three charges are still enough").hasSize(1);
        proposals.exclude(telecom().id(), run.get(2));

        assertThat(proposals.proposals()).isEmpty();
        assertThat(proposals.exclusions()).extracting(ExcludedCharge::transactionId).containsExactlyInAnyOrder(extra, run.get(3), run.get(2));

        proposals.includeAgain(run.get(2));
        assertThat(proposals.proposals()).hasSize(1);
        assertThat(proposals.storedExclusions()).extracting(StoredExclusion::transactionId).containsExactlyInAnyOrder(extra, run.get(3));
    }

    @Test
    void anExclusionIsNotDeletedByDetectionAndShowsTheTransactionAsItIsNow() {
        long extra = telecomWithAnExtraCharge();
        proposals.exclude(telecom().id(), extra);

        proposals.detect();
        proposals.detect();

        assertThat(proposals.storedExclusions()).extracting(StoredExclusion::transactionId).containsExactly(extra);
        assertThat(proposals.exclusions()).singleElement().satisfies(charge -> {
            assertThat(charge.transactionId()).isEqualTo(extra);
            assertThat(charge.booked()).isEqualTo(LocalDate.of(2026, 10, 6));
            assertThat(charge.amount()).isEqualTo(Money.parse("20.00"));
            assertThat(charge.counterparty()).isEqualTo("Example Telecom");
            assertThat(charge.account()).isEqualTo("Everyday");
        });
    }

    @Test
    void aChargeThatIsNotOfTheProposalOrAProposalThatIsNotOpenIsRefusedAndNothingIsStored() {
        long extra = telecomWithAnExtraCharge();
        long unrelated = charge("2026-12-01", -999, "Corner Grocery", null);
        FixedCostProposal proposal = telecom();

        refuse(Reason.CHARGE_NOT_IN_PROPOSAL, () -> proposals.exclude(proposal.id(), unrelated));
        refuse(Reason.CHARGE_NOT_IN_PROPOSAL, () -> proposals.exclude(proposal.id(), 99999));
        refuse(Reason.PROPOSAL_NOT_OPEN, () -> proposals.exclude(99999, extra));
        refuse(Reason.EXCLUSION_NOT_FOUND, () -> proposals.includeAgain(extra));
        assertThat(proposals.storedExclusions()).isEmpty();
    }

    @Test
    void excludingTheSameChargeTwiceStoresOneRowAndTheOtherProposalsAreUntouched() {
        long extra = telecomWithAnExtraCharge();
        charge("2026-10-05", -3000, "Example Gym", GYM_IBAN);
        charge("2026-11-05", -3000, "Example Gym", GYM_IBAN);
        charge("2026-12-05", -3000, "Example Gym", GYM_IBAN);
        proposals.detect();
        int proposalsBefore = proposals.proposals().size();
        long telecomId = telecom().id();

        proposals.exclude(telecomId, extra);
        assertThatThrownBy(() -> proposals.exclude(telecomId, extra)).isInstanceOf(FixedCostException.class);

        assertThat(proposals.storedExclusions()).hasSize(1);
        assertThat(proposals.proposals()).hasSize(proposalsBefore);
        assertThat(proposals.proposals()).anyMatch(p -> p.name().equals("Example Gym"));
    }

    private static final class FixedDay extends Clock {
        private final Instant now;

        FixedDay(LocalDate day) {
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
