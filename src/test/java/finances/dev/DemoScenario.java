package finances.dev;

import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.money.Money;
import finances.sync.AfterTaxService;
import finances.sync.BankSyncService;
import finances.sync.BusinessFixedCostsService;
import finances.sync.FakeAfterTaxSource;
import finances.sync.FakeBusinessFixedCostsSource;
import finances.sync.FakeEnableBanking;
import finances.sync.FakePrivateExpensesSource;
import finances.sync.PrivateExpensesService;
import finances.sync.SyncTrigger;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.ApplicationContext;

/**
 * The fixed scenarios of the demo (issue #189), chosen with {@code demo.sh [scenario]}. Each one starts from the full set and changes only what
 * makes it that scenario, through the services and the fakes on this machine, so the pages show a real state and not a drawn one. Test scope only.
 */
enum DemoScenario {

    /** Today's demo: every page has content, plus one stale figure, a proposal and a transfer. */
    FULL,
    /** A fresh installation: no accounts and no data; nothing is filled and no source is fetched. */
    EMPTY,
    /** Private free to spend is below zero: a private reservation that is already held back is larger than the balances. */
    NEGATIVE,
    /** Every source failed after its last good answer: the bank, the after-tax figure, the private expenses and the business fixed costs. */
    STALE;

    /** Held back for a fictional tax bill: far above the 2,450.67 of the everyday account, so the figure is below zero on any day. */
    static final long NEGATIVE_RESERVED_CENTS = 1_000_000;

    String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    static DemoScenario parse(String name) {
        for (DemoScenario scenario : values()) {
            if (scenario.label().equals(name)) {
                return scenario;
            }
        }
        throw new IllegalArgumentException("Unknown scenario \"" + name + "\"; choose full, empty, negative or stale.");
    }

    /** Changes the full set into this scenario. Not called for {@link #EMPTY}, which has nothing filled. */
    void arrange(ApplicationContext context, FakeAfterTaxSource source, FakeBusinessFixedCostsSource costs, FakePrivateExpensesSource expenses,
            FakeEnableBanking bank) {
        switch (this) {
            case NEGATIVE -> {
                LocalDate today = LocalDate.now(context.getBean(Clock.class));
                Money amount = Money.eur(NEGATIVE_RESERVED_CENTS);
                context.getBean(ReservationService.class).create("Tax bill (fictional)", Scope.PRIVATE, amount, today.plusMonths(2), false, amount);
            }
            case STALE -> {
                source.answer(500, "{}");
                context.getBean(AfterTaxService.class).test();
                costs.answer(500, "{}");
                context.getBean(BusinessFixedCostsService.class).test();
                expenses.answer(500, "{}");
                context.getBean(PrivateExpensesService.class).test();
                bank.fail(FakeEnableBanking.CURRENT_UID, "error-rate-limit");
                context.getBean(BankSyncService.class).syncAll(SyncTrigger.USER, Map.of());
            }
            default -> {
            }
        }
    }
}
