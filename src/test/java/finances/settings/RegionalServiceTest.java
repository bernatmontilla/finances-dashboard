package finances.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.Language;
import finances.money.Regional;
import java.nio.file.Path;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteDataSource;

/** The currency (docs/decisions/main-currency.md) and the language (docs/decisions/languages.md) of the installation on a real, migrated SQLite file, without the web layer. Fictional data only. */
class RegionalServiceTest {

    @TempDir
    Path folder;

    private JdbcClient jdbc;
    private RegionalService regional;

    @BeforeEach
    void open() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        regional = new RegionalService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        regional.refresh();
    }

    @AfterEach
    void backToTheDefault() {
        Regional.useCurrency(Regional.DEFAULT_CURRENCY);
        Regional.useLanguage(Language.ENGLISH);
    }

    private List<String> categories() {
        return jdbc.sql("select name from category order by id").query(String.class).list();
    }

    @Test
    void theStarterCategoriesAreTheOnesTheMessagesName() {
        assertThat(RegionalService.STARTER_CATEGORIES.stream().map(key -> Language.ENGLISH.text("builtin.category." + key)).toList()).isEqualTo(categories());
        assertThat(jdbc.sql("select id from category order by id").query(Integer.class).list()).as("they are found by their id")
                .isEqualTo(java.util.stream.IntStream.rangeClosed(1, RegionalService.STARTER_CATEGORIES.size()).boxed().toList());
    }

    @Test
    void aNewLanguageIsKeptAndTheNamesTheApplicationGaveGoAlong() {
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Private expenses (bookkeeping)', 'private', 'current', 'bookkeeping', 'x')").update();
        jdbc.sql("insert into income_source (name, kind, builtin, created_at) values ('Paid by the business', 'irregular', 'business_paid', 'x')").update();

        regional.chooseLanguage(Language.DUTCH);

        assertThat(Regional.language()).isEqualTo(Language.DUTCH);
        assertThat(categories()).containsExactly("Boodschappen", "Wonen", "Energie", "Gezondheid", "Winkelen", "Uit eten", "Verzekeringen", "Telecom", "Vervoer",
                "Abonnementen", "Inkomsten", "Belastingen", "Zakelijke kosten");
        assertThat(jdbc.sql("select name from account").query(String.class).single()).isEqualTo("Privé-uitgaven (boekhouding)");
        assertThat(jdbc.sql("select name from income_source").query(String.class).single()).isEqualTo("Betaald door de zaak");
        Regional.useLanguage(Language.ENGLISH);
        regional.refresh();
        assertThat(Regional.language()).as("read again from the database, as after a restart or a restore").isEqualTo(Language.DUTCH);

        regional.chooseLanguage(Language.SPANISH);
        assertThat(categories()).contains("Supermercado", "Energía", "Gastos del negocio");
        regional.chooseLanguage(Language.ENGLISH);
        assertThat(categories()).contains("Groceries", "Energy", "Business costs").doesNotContain("Supermercado");
    }

    @Test
    void aNameOfTheOwnerNeverChangesWithTheLanguage() {
        jdbc.sql("update category set name = 'Food' where name = 'Groceries'").update();
        jdbc.sql("insert into category (name, created_at) values ('WONEN', 'x'), ('Hobby', 'x'), ('Energía verde', 'x')").update();
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Private expenses (bookkeeping)', 'private', 'current', 'manual', 'x')").update();
        jdbc.sql("insert into income_source (name, kind, builtin, created_at) values ('Paid by the business', 'irregular', 'business_paid', 'x')").update();
        jdbc.sql("insert into business_paid_name (id, name, changed_at) values (1, 'Paid by the business', 'x')").update();

        regional.chooseLanguage(Language.DUTCH);

        assertThat(categories()).as("its own name, and a starter whose new name is taken").contains("Food", "Housing", "WONEN", "Hobby", "Energía verde", "Energie")
                .doesNotContain("Boodschappen", "Wonen");
        assertThat(jdbc.sql("select name from account").query(String.class).single()).as("an account of the owner").isEqualTo("Private expenses (bookkeeping)");
        assertThat(jdbc.sql("select name from income_source").query(String.class).single()).as("a name the owner chose").isEqualTo("Paid by the business");
    }

    @Test
    void aCategoryTheOwnerMadeIsNotTakenForAStarterOfTheSameName() {
        jdbc.sql("update category set name = 'Food' where name = 'Groceries'").update();
        jdbc.sql("insert into category (name, created_at) values ('Boodschappen', 'x')").update();

        regional.chooseLanguage(Language.DUTCH);
        regional.chooseLanguage(Language.ENGLISH);

        assertThat(categories()).contains("Food", "Boodschappen").doesNotContain("Groceries");
    }

    @Test
    void aStarterThatHadToKeepItsNameStillGoesAlongLater() {
        jdbc.sql("insert into category (name, created_at) values ('Gezondheid', 'x')").update();

        regional.chooseLanguage(Language.DUTCH);
        assertThat(categories()).contains("Health", "Gezondheid");
        regional.chooseLanguage(Language.SPANISH);
        assertThat(categories()).contains("Salud", "Gezondheid").doesNotContain("Health");
    }

    @Test
    void aLanguageThisVersionDoesNotKnowIsReadAsEnglish() {
        jdbc.sql("update appearance set language = 'xx'").update();
        regional.refresh();
        assertThat(Regional.language()).isEqualTo(Language.ENGLISH);
    }

    private void account() {
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at, currency) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-01-01T10:00:00Z', (select currency from appearance))").update();
    }

    @Test
    void aFreshInstallationIsInEuroAndCanChoose() {
        assertThat(Regional.currency()).isEqualTo("EUR");
        assertThat(regional.currencyCanChange()).isTrue();
    }

    @Test
    void anotherCurrencyIsKeptAndReachesTheRowsThatHoldNoAmountYet() {
        account();

        assertThat(regional.chooseCurrency("USD")).isTrue();

        assertThat(Regional.currency()).isEqualTo("USD");
        assertThat(jdbc.sql("select currency from account").query(String.class).single()).isEqualTo("USD");
        Regional.useCurrency("EUR");
        regional.refresh();
        assertThat(Regional.currency()).as("read again from the database, as after a restart or a restore").isEqualTo("USD");
        assertThat(regional.currencyCanChange()).as("a mistake can still be put right").isTrue();
    }

    @Test
    void onceAnAmountIsStoredTheCurrencyStays() {
        account();
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (1, 10000, 'EUR', '2026-01-31', '2026-01-31T10:00:00Z')").update();

        assertThat(regional.currencyCanChange()).isFalse();
        assertThat(regional.chooseCurrency("USD")).isFalse();
        assertThat(regional.chooseCurrency("EUR")).as("the same one again is no change").isTrue();

        assertThat(Regional.currency()).isEqualTo("EUR");
        assertThat(jdbc.sql("select currency from appearance").query(String.class).single()).isEqualTo("EUR");
        assertThat(jdbc.sql("select distinct currency from balance").query(String.class).single()).isEqualTo("EUR");
    }

    @Test
    void anAmountWithoutACurrencyBesideItCountsToo() {
        jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, mismatch) values ('2026-01-31T10:00:00Z', '2026-01-31T09:00:00Z', 0, 0)").update();

        assertThat(regional.chooseCurrency("USD")).isFalse();
    }

    @Test
    void aCurrencyThatIsNotInTheListIsNeverStored() {
        for (String code : List.of("JPY", "usd", "", "XXX")) {
            assertThatThrownBy(() -> regional.chooseCurrency(code)).as(code).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(jdbc.sql("select currency from appearance").query(String.class).single()).isEqualTo("EUR");
    }

    @Test
    void theDatabaseRefusesASecondCurrency() {
        account();
        assertThatThrownBy(() -> jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (1, 1, 'USD', '2026-01-31', 'x')").update())
                .isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update account set currency = 'USD'").update()).isNotNull();
        regional.chooseCurrency("USD");
        assertThatThrownBy(() -> jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (1, 1, 'EUR', '2026-01-31', 'x')").update())
                .isNotNull();
    }

    @Test
    void aWarningLimitOrAFigureOfADayIsAnAmountToo() {
        jdbc.sql("update notification_settings set forecast_warn_below_cents = 50000").update();
        assertThat(regional.chooseCurrency("USD")).isFalse();
        jdbc.sql("update notification_settings set forecast_warn_below_cents = null").update();
        assertThat(regional.currencyCanChange()).isTrue();
        jdbc.sql("insert into private_free_day (day, free_cents, reserved_cents, stale, recorded_at) values ('2026-01-31', 0, 0, 0, 'x')").update();
        assertThat(regional.chooseCurrency("USD")).isFalse();
    }

    /** Countries leave their currency and Java's list follows; the amounts of an installation stay what they are. */
    @Test
    void aStoredCurrencyThatNoCountryUsesAnyMoreStays() {
        assertThat(Regional.supportedCurrencies()).doesNotContain("DEM");
        jdbc.sql("update appearance set currency = 'DEM'").update();

        regional.refresh();

        assertThat(Regional.currency()).isEqualTo("DEM");
        assertThatThrownBy(() -> Regional.useCurrency("JPY")).isInstanceOf(finances.money.UnsupportedCurrencyException.class);
    }

    /** Every place that can hold an amount is looked at before the currency changes, or its rows cannot be there without a row that is. */
    @Test
    void everyAmountInTheDatabaseIsLookedAt() {
        List<String> tables = new java.util.ArrayList<>(jdbc.sql("select distinct m.name from sqlite_master m join pragma_table_info(m.name) c "
                + "where m.type = 'table' and c.name like '%\\_cents' escape '\\' order by m.name").query(String.class).list());
        tables.removeAll(RegionalService.HOLDERS.stream().map(RegionalService.Holder::table).toList());
        tables.removeAll(RegionalService.WITHOUT_CURRENCY.stream().map(RegionalService.Holder::table).toList());
        assertThat(tables).as("each belongs to a row of a table that is looked at").containsExactly("advance_settlement", "after_tax_reserved",
                "fixed_cost_price_kept", "split_advance", "split_no_category_part", "transaction_split", "transaction_split_part");
    }

    /** A new table with a currency must join the list and get its two triggers, or a change of the currency would leave it behind. */
    @Test
    void everyTableWithACurrencyIsKnownAndGuarded() {
        List<String> tables = jdbc.sql("select m.name from sqlite_master m join pragma_table_info(m.name) c where m.type = 'table' and c.name = 'currency' "
                + "and m.name not in ('appearance', 'bank_account') order by m.name").query(String.class).list(); // bank_account: what the bank says, any currency
        assertThat(RegionalService.HOLDERS.stream().map(RegionalService.Holder::table).sorted().toList()).isEqualTo(tables);
        for (String table : tables) {
            assertThat(jdbc.sql("select name from sqlite_master where type = 'trigger' and tbl_name = ? and name like '%_currency_%' order by name").param(table)
                    .query(String.class).list()).containsExactly(table + "_currency_added", table + "_currency_changed");
            assertThat(jdbc.sql("select sql from sqlite_master where type = 'table' and name = ?").param(table).query(String.class).single())
                    .doesNotContain("currency = 'EUR'");
        }
    }
}
