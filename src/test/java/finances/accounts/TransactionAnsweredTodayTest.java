package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The "Up next" read and the "done today" count of To do (issue #742), on a real migrated SQLite file. Fictional data only. */
class TransactionAnsweredTodayTest {

    /** Noon in Amsterdam on 2026-11-15 (winter time, one hour ahead of UTC). */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T11:00:00Z"), ZoneId.of("Europe/Amsterdam"));
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 15);
    private static final LocalDate BOOKED = LocalDate.of(2026, 10, 10);

    private TransactionService transactions;
    private JdbcClient jdbc;
    private Account everyday;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        AccountService accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, new DataSourceTransactionManager(dataSource));
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private long row(String reference, LocalDate booked) {
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(booked, null, -100, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", reference, TransactionStatus.BOOKED, reference, "raw")));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private void category(long id, String setAt) {
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, 1, ?)").param(id).param(setAt).update();
    }

    private void noCategory(long id, String setAt) {
        jdbc.sql("insert into transaction_no_category (transaction_id, set_at) values (?, ?)").param(id).param(setAt).update();
    }

    private void skip(long id, String setAt) {
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, ?)").param(id).param(setAt).update();
    }

    private void split(long id, String setAt) {
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, ?)").param(id).param(setAt).update();
    }

    // ----- Up next

    @Test
    void upNextReadsTheRowsFromAPositionOnInInboxOrderAndNeverFailsAtTheEdges() {
        row("R1", BOOKED);
        row("R2", BOOKED.plusDays(1));
        row("R3", BOOKED.plusDays(2));

        assertThat(transactions.reviewInboxFrom(1, 4)).extracting(Transaction::shownDescription).containsExactly("R2", "R1");
        assertThat(transactions.reviewInboxFrom(-2, 4)).extracting(Transaction::shownDescription).containsExactly("R3", "R2", "R1");
        assertThat(transactions.reviewInboxFrom(0, 2)).hasSize(2);
        assertThat(transactions.reviewInboxFrom(3, 4)).isEmpty();
        assertThat(transactions.reviewInboxFrom(9, 4)).isEmpty();
    }

    // ----- done today

    @Test
    void everyKindOfHandAnswerSetTodayCountsOnceAndNothingElseDoes() {
        String today = "2026-11-15T09:00:00Z";
        category(row("A1", BOOKED), today);
        noCategory(row("A2", BOOKED), today);
        skip(row("A3", BOOKED), today);
        split(row("A4", BOOKED), today);
        long both = row("A5", BOOKED);
        category(both, today);
        split(both, "2026-11-15T09:30:00.5Z");
        category(row("A6", BOOKED), "2026-11-14T09:00:00Z");
        long rule = row("A7", BOOKED);
        jdbc.sql("update transactions set rule_category_id = 1, rules_checked = 1 where id = ?").param(rule).update();
        row("A8", BOOKED);
        category(row("A9", LocalDate.of(2026, 9, 30)), today);

        assertThat(transactions.reviewAnsweredOn(TODAY)).as("4 kinds, one row with two, none of yesterday, rule, open or before the start").isEqualTo(5);
        assertThat(transactions.reviewAnsweredOn(TODAY.minusDays(1))).isEqualTo(1);
    }

    @Test
    void theDayIsTheOwnersDayInTheClocksZoneWhateverTheFractionOfTheStoredMoment() {
        category(row("T1", BOOKED), "2026-11-14T23:30:00Z");
        category(row("T2", BOOKED), "2026-11-14T23:30:00.5Z");
        category(row("T3", BOOKED), "2026-11-15T23:30:00Z");
        category(row("T4", BOOKED), "2026-11-15T23:30:00.123456Z");
        category(row("T5", BOOKED), "2026-11-15T22:59:59.999999Z");

        assertThat(transactions.reviewAnsweredOn(TODAY)).as("00:30 local counts, 00:30 the next day does not").isEqualTo(3);
        assertThat(transactions.reviewAnsweredOn(TODAY.plusDays(1))).isEqualTo(2);
    }

    @Test
    void noAnswerGivesZero() {
        row("N1", BOOKED);

        assertThat(transactions.reviewAnsweredOn(TODAY)).isZero();
    }
}
