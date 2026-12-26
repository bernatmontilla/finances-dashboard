package finances.settings;

import finances.money.Regional;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.stream.Stream;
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

    /** Amounts that are stored without a currency beside them: from a source, by the owner, or as the figure of a day in the charts. */
    static final List<Holder> WITHOUT_CURRENCY = List.of(new Holder("after_tax_value", "true"), new Holder("income_expected", "true"),
            new Holder("business_available_day", "true"), new Holder("private_free_day", "true"), new Holder("fixed_cost_rejection", "true"),
            new Holder("income_rejection", "true"), new Holder("notification_settings",
                    "free_to_spend_below_cents > 0 or business_available_below_cents > 0 or forecast_warn_below_cents > 0"));

    record Holder(String table, String holdsAmount) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate inTransaction;

    public RegionalService(JdbcClient jdbc, TransactionTemplate inTransaction) {
        this.jdbc = jdbc;
        this.inTransaction = inTransaction;
    }

    /** Takes over what the database says now. One at a time with {@link #chooseCurrency}, so a page that read the old one cannot put it back. */
    @PostConstruct
    public synchronized void refresh() {
        Regional.useCurrency(stored());
    }

    /** Whether another currency can still be chosen: no amount is stored yet. */
    public boolean currencyCanChange() {
        return Stream.concat(HOLDERS.stream(), WITHOUT_CURRENCY.stream()).noneMatch(holder ->
                any("select exists (select 1 from " + holder.table() + " where " + holder.holdsAmount() + ")"));
    }

    /**
     * Makes {@code code} the currency of the installation.
     *
     * @return false when an amount is stored already and {@code code} is another currency than the current one: nothing was changed
     */
    public synchronized boolean chooseCurrency(String code) {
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
                .filter(Regional::canBeShown).orElse(Regional.DEFAULT_CURRENCY);
    }

    private boolean any(String sql) {
        return jdbc.sql(sql).query(Boolean.class).single();
    }
}
