package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * A bank that gives three references to fourteen payments, read every few days for weeks: whatever the order, every payment is stored once and keeps the
 * owner's note (code review of 23 December 2026). The histories are random with a fixed seed, so a failure repeats. Fictional data only.
 */
class BankReferenceHistoriesTest {

    private static final LocalDate START = LocalDate.of(2026, 6, 1);
    private static final int HISTORIES = 60;
    private static final int PAYMENTS = 14;
    private static final int OVERLAP_DAYS = 7;

    private record Payment(String name, LocalDate pending, LocalDate booked, long cents, String counterparty, String reference) {

        boolean isBooked(LocalDate today) {
            return !booked.isAfter(today);
        }

        LocalDate date(LocalDate today) {
            return isBooked(today) ? booked : pending;
        }

        DeliveredTransaction on(LocalDate today) {
            return new DeliveredTransaction(date(today), null, cents, Money.EUR, counterparty, "NL10SHOP0000000101", name,
                    isBooked(today) ? TransactionStatus.BOOKED : TransactionStatus.PENDING, reference, "{\"entry_reference\":\"" + reference + "\"}");
        }
    }

    private AccountService accounts;
    private TransactionService transactions;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        Clock clock = Clock.fixed(Instant.parse("2026-08-01T10:00:00Z"), ZoneOffset.UTC);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
    }

    @Test
    void everyPaymentIsStoredOnceWithItsOwnNoteHoweverTheReferencesRepeat() {
        for (int seed = 1; seed <= HISTORIES; seed++) {
            Random random = new Random(seed);
            long account = accounts.addManual("Everyday " + seed, Scope.PRIVATE, Kind.CURRENT, null).id();
            List<Payment> payments = payments(random);
            LocalDate last = null;
            for (int day = 0; day <= 45; day += 1 + random.nextInt(3)) {
                LocalDate today = START.plusDays(day);
                LocalDate from = last == null ? null : last.minusDays(OVERLAP_DAYS);
                List<DeliveredTransaction> batch = new ArrayList<>(payments.stream()
                        .filter(p -> !p.date(today).isAfter(today) && (from == null || !p.date(today).isBefore(from))).map(p -> p.on(today)).toList());
                Collections.shuffle(batch, random);
                transactions.deliverFromBank(account, batch, from);
                stored(account).stream().filter(t -> t.note() == null).forEach(t -> transactions.setNote(t.id(), "About " + t.description()));
                last = today;
            }

            assertThat(stored(account)).as("history " + seed).extracting(t -> t.bookingDate() + " " + t.description() + " " + t.pending() + " " + t.note())
                    .containsExactlyInAnyOrderElementsOf(payments.stream().map(p -> p.booked() + " " + p.name() + " false About " + p.name()).toList());
        }
    }

    private List<Transaction> stored(long account) {
        return transactions.forAccount(account, 0).items();
    }

    private static List<Payment> payments(Random random) {
        List<Payment> payments = new ArrayList<>();
        for (int i = 0; i < PAYMENTS; i++) {
            LocalDate pending = START.plusDays(random.nextInt(25));
            payments.add(new Payment("Payment " + i, pending, pending.plusDays(random.nextInt(4)), random.nextBoolean() ? -1000 : -2000,
                    random.nextBoolean() ? "Corner Grocery" : "Example Energy", "R" + random.nextInt(3)));
        }
        return payments;
    }
}
