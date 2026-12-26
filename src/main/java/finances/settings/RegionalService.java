package finances.settings;

import finances.money.Regional;
import jakarta.annotation.PostConstruct;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The currency of the installation ({@code docs/decisions/main-currency.md}): kept in {@code appearance}, written only here, and handed to {@link Regional}
 * for the calculations and the pages. {@link #refresh()} reads it again on every page, because a restore swaps the database file under a running
 * application. Nothing is ever converted: another currency can be chosen only while no amount is stored, so no figure changes its meaning.
 */
@Service
public class RegionalService {

    /** Every table whose rows carry the currency, with what makes a row hold an amount ({@code V70__main_currency.sql}); {@code false} for none. */
    static final List<Holder> HOLDERS = List.of(new Holder("account", "false"), new Holder("balance", "true"), new Holder("transactions", "true"),
            new Holder("reservation", "true"), new Holder("fixed_cost", "true"), new Holder("fixed_cost_proposal", "true"),
            new Holder("income_source", "amount_cents is not null"), new Holder("income_proposal", "true"), new Holder("budget", "true"),
            new Holder("investment_flow", "true"), new Holder("savings_goal", "true"), new Holder("debt_terms", "true"),
            new Holder("business_fixed_cost", "true"));

    /** Amounts that are stored without a currency beside them. */
    private static final List<String> WITHOUT_CURRENCY = List.of("after_tax_value", "income_expected");

    record Holder(String table, String holdsAmount) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate inTransaction;

    public RegionalService(JdbcClient jdbc, TransactionTemplate inTransaction) {
        this.jdbc = jdbc;
        this.inTransaction = inTransaction;
    }

    /** Takes over what the database says now. */
    @PostConstruct
    public void refresh() {
        Regional.useCurrency(stored());
    }

    /** Whether another currency can still be chosen: no amount is stored yet. */
    public boolean currencyCanChange() {
        for (Holder holder : HOLDERS) {
            if (any("select exists (select 1 from " + holder.table() + " where " + holder.holdsAmount() + ")")) {
                return false;
            }
        }
        for (String table : WITHOUT_CURRENCY) {
            if (any("select exists (select 1 from " + table + ")")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Makes {@code code} the currency of the installation.
     *
     * @return false when an amount is stored already and {@code code} is another currency than the current one: nothing was changed
     */
    public boolean chooseCurrency(String code) {
        if (!Regional.supportedCurrencies().contains(code)) {
            throw new IllegalArgumentException("Not a currency an installation can have.");
        }
        Boolean changed = inTransaction.execute(status -> {
            // The write comes first: it takes the lock, so no amount can be stored between the check and the change.
            int rows = jdbc.sql("update appearance set currency = ? where id = 1 and currency <> ?").params(code, code).update();
            if (rows == 0) {
                return true;
            }
            if (!currencyCanChange()) {
                status.setRollbackOnly();
                return false;
            }
            for (Holder holder : HOLDERS) {
                jdbc.sql("update " + holder.table() + " set currency = ?").param(code).update();
            }
            return true;
        });
        refresh();
        return Boolean.TRUE.equals(changed);
    }

    private String stored() {
        return jdbc.sql("select currency from appearance where id = 1").query(String.class).optional()
                .filter(Regional.supportedCurrencies()::contains).orElse(Regional.DEFAULT_CURRENCY);
    }

    private boolean any(String sql) {
        return jdbc.sql(sql).query(Boolean.class).single();
    }
}
