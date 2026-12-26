package finances.settings;

import finances.money.Language;
import finances.money.Regional;
import jakarta.annotation.PostConstruct;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The currency ({@code docs/decisions/main-currency.md}) and the language ({@code docs/decisions/languages.md}) of the installation: kept in
 * {@code appearance}, written only here, and handed to {@link Regional} for the calculations and the pages. {@link #refresh()} reads it again on every page, because a restore swaps the database file under a running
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

    /** The categories every installation starts with, in the order of their ids ({@code V15__categories.sql}), as in the message keys {@code builtin.category.*}. */
    static final List<String> STARTER_CATEGORIES = List.of("groceries", "housing", "energy", "health", "shopping", "eatingOut", "insurance", "telecom",
            "transport", "subscriptions", "income", "taxes", "businessCosts");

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
        Regional.useLanguage(storedLanguage());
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

    /**
     * Makes {@code language} the language of the installation. The names the application itself gave go along: a starter category, the income source
     * "Paid by the business" and the account of the bookkeeping, each only while it still has the name it was made with, and a category only when no
     * other one has the new name. Every other name is the owner's and stays (AGENTS.md, hard rule 10).
     */
    public synchronized void chooseLanguage(Language language) {
        inTransaction.executeWithoutResult(status -> {
            // The write comes first: it takes the lock, so the language that is replaced is the one read here.
            jdbc.sql("update appearance set language = language where id = 1").update();
            if (storedLanguage() == language) {
                return;
            }
            jdbc.sql("update appearance set language = ? where id = 1").param(language.code()).update();
            for (int i = 0; i < STARTER_CATEGORIES.size(); i++) {
                // By its id: the owner may have made a category with the same name, and an id is never given twice.
                rename("category", "builtin.category." + STARTER_CATEGORIES.get(i), language, "id = " + (i + 1));
            }
            rename("income_source", "builtin.income.businessPaid", language, "builtin = 'business_paid' and not exists (select 1 from business_paid_name)");
            rename("account", "builtin.account.bookkeeping", language, "source = 'bookkeeping'");
        });
        refresh();
    }

    /** Gives the one row of {@code which} the name of {@code key} in this language, if it has that name in any other: it may have kept an older one. */
    private void rename(String table, String key, Language language, String which) {
        String name = language.text(key);
        List<String> builtIn = Arrays.stream(Language.values()).map(each -> each.text(key)).toList();
        Optional<String> current = jdbc.sql("select name from " + table + " where " + which).query(String.class).optional();
        if (current.isEmpty() || !builtIn.contains(current.get())) {
            return;
        }
        // Compared here and not in SQL, whose lower() leaves accented letters alone.
        boolean taken = "category".equals(table) && jdbc.sql("select name from category where not (" + which + ")").query(String.class).list().stream()
                .anyMatch(other -> other.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT)));
        if (!taken) {
            jdbc.sql("update " + table + " set name = ? where " + which).param(name).update();
        }
    }

    private Language storedLanguage() {
        return jdbc.sql("select language from appearance where id = 1").query(String.class).optional().flatMap(Language::of).orElse(Language.ENGLISH);
    }

    private String stored() {
        return jdbc.sql("select currency from appearance where id = 1").query(String.class).optional()
                .filter(Regional::canBeShown).orElse(Regional.DEFAULT_CURRENCY);
    }

    private boolean any(String sql) {
        return jdbc.sql(sql).query(Boolean.class).single();
    }
}
