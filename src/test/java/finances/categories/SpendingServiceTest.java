package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.SpendingService.LeftOut;
import finances.categories.SpendingService.Spending;
import finances.data.VisitMemory;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * The one calculation of "spent per category per month" on a real migrated SQLite file, without the web layer (issue #120): what counts,
 * what does not, splits to the cent, rule 1 for incoming money, and a range of months in one go. Fictional data only.
 */
class SpendingServiceTest {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private TransferService transfers;
    private CategoryService categories;
    private IncomeService income;
    private SpendingService spending;
    private Account everyday;
    private long groceries;
    private long shopping;
    private long eatingOut;
    private long housing;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        transfers = new TransferService(jdbc, clock, manager);
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), transfers, 500);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        spending = new SpendingService(jdbc, income);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        groceries = id("Groceries");
        shopping = id("Shopping");
        eatingOut = id("Eating out");
        housing = id("Housing");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private long deliver(Account account, String day, long cents, TransactionStatus status, String counterparty, String iban) {
        String reference = "ref-" + (++references);
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id()).query(Long.class)
                .single();
    }

    private long book(Account account, String day, long cents, Long category) {
        long id = deliver(account, day, cents, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        if (category != null) {
            categories.setHand(id, category);
        }
        return id;
    }

    private long spent(Long category, String month) {
        return spending.spent(YearMonth.parse(month)).getOrDefault(category, 0L);
    }

    // ----- a scope change never leaves a category of the old scope on an account (issue #531)

    @Test
    void afterAScopeChangeThatWasRefusedUntilTheChoicesWereRemovedPrivateSpendingHoldsNoBusinessCategory() {
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long businessCosts = id("Business costs");
        long row = book(company, "2026-11-05", -4000, businessCosts);
        assertThat(spent(businessCosts, "2026-11")).isZero(); // a business account is not private spending

        assertThatThrownBy(() -> categories.saveUnlessScopeBlocked(company.id(), Scope.PRIVATE, 20,
                () -> accounts.update(company.id(), "Company", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003")))
                .isInstanceOf(CategoryService.ScopeChangeRefused.class);
        assertThat(spending.spent(NOVEMBER)).isEmpty();

        categories.removeHand(row);
        categories.saveUnlessScopeBlocked(company.id(), Scope.PRIVATE, 20,
                () -> accounts.update(company.id(), "Company", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003"));

        assertThat(spending.spent(NOVEMBER)).doesNotContainKey(businessCosts);
        assertThat(spending.spent(NOVEMBER)).hasSize(1).containsEntry(null, 4000L); // now an uncategorised private expense, not a business category
    }

    // ----- while a page is made the months are read once (docs/decisions/visit-memory.md)

    @Test
    void monthsThatOverlapGiveTheSameFiguresInAVisitAsWithoutOne() {
        for (int month = 1; month <= 12; month++) {
            String day = YearMonth.of(2026, month).atDay(5).toString();
            book(everyday, day, -1000L * month, month % 3 == 0 ? null : groceries);
            book(everyday, day, -250, shopping);
            book(everyday, day, month % 2 == 0 ? 5000 : 300, month % 2 == 0 ? null : shopping); // other income, or a refund
        }
        long left = book(everyday, "2026-06-07", -7700, eatingOut);
        long split = book(everyday, "2026-05-20", -6000, null);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(groceries), "20.00", ""), noCategory("15.00"),
                new SplitParts.Row(String.valueOf(shopping), "", "")));
        jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) select id, ?, '2026-11-21T10:00:00Z' from split_advance"
                + " where transaction_id = ? and position = 1").params(shopping, dinner()).update();
        List<Supplier<Object>> questions = List.of(
                () -> spending.spending(YearMonth.of(2026, 4), YearMonth.of(2026, 6)),
                () -> spending.payments(YearMonth.of(2026, 2), YearMonth.of(2026, 9), 31),
                () -> spending.spending(YearMonth.of(2025, 1), YearMonth.of(2026, 12)),
                () -> spending.spending(YearMonth.of(2026, 5), YearMonth.of(2026, 7), Set.of(left)),
                () -> spending.spending(YearMonth.of(2026, 5), YearMonth.of(2026, 7), Set.of(), Set.of()),
                () -> spending.payments(YearMonth.of(2026, 6), YearMonth.of(2026, 6), 6),
                () -> spending.spent(YearMonth.of(2027, 1)));
        List<Object> without = questions.stream().map(Supplier::get).toList();
        VisitMemory.begin();
        try {
            assertThat(questions.stream().map(Supplier::get).map(SpendingServiceTest::inAnyOrder).toList())
                    .isEqualTo(without.stream().map(SpendingServiceTest::inAnyOrder).toList());
            assertThat(VisitMemory.isOn()).isTrue();
        } finally {
            VisitMemory.end();
        }
        assertThat(((SpendingService.Payments) without.get(1)).counted()).isNotEmpty();
        assertThat(((SpendingService.Payments) without.get(1)).leftOut()).isNotEmpty();
    }

    /** The same answer with its rows sorted: nothing says in which order they come. */
    private static Object inAnyOrder(Object answer) {
        return switch (answer) {
            case Spending sums -> List.of(sums.spent(), sorted(sums.leftOut()));
            case SpendingService.Payments payments -> List.of(sorted(payments.counted()), sorted(payments.leftOut()));
            default -> answer;
        };
    }

    private static List<String> sorted(List<?> rows) {
        return rows.stream().map(Object::toString).sorted().toList();
    }

    // ----- what counts

    @Test
    void spentIsMinusTheSumOfTheSignedAmountsPerCategoryAndRowsWithoutACategoryHaveTheNullKey() {
        book(everyday, "2026-11-03", -5000, groceries);
        book(everyday, "2026-11-04", -1234, groceries);
        book(everyday, "2026-11-05", -2000, null);

        assertThat(spending.spent(NOVEMBER)).hasSize(2).containsEntry(groceries, 6234L).containsEntry(null, 2000L);
    }

    @Test
    void aRuleGivenCategoryCountsAndTheOwnersChoiceBeatsIt() {
        long byRule = book(everyday, "2026-11-03", -1000, null);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(shopping, byRule).update();
        long both = book(everyday, "2026-11-04", -2000, groceries);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(shopping, both).update();

        assertThat(spent(shopping, "2026-11")).isEqualTo(1000);
        assertThat(spent(groceries, "2026-11")).isEqualTo(2000);
    }

    @Test
    void aRowMarkedNoCategoryByHandCountsToNoCategoryEvenWhenARuleWouldMatch() {
        long marked = book(everyday, "2026-11-03", -1000, null);
        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, groceries));
        categories.categoriseNew();
        assertThat(spent(groceries, "2026-11")).isEqualTo(1000);

        categories.setNone(marked);

        assertThat(spent(groceries, "2026-11")).isZero();
        assertThat(spending.spent(NOVEMBER)).containsEntry(null, 1000L);
    }

    @Test
    void transfersPendingRowsAndRemovedPrivateExpensesAddNothing() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long out = deliver(everyday, "2026-11-03", -10000, TransactionStatus.BOOKED, "Sam Voorbeeld", "NL24XMPL0000000002");
        deliver(savings, "2026-11-03", 10000, TransactionStatus.BOOKED, "Sam Voorbeeld", "NL51XMPL0000000001");
        long pending = deliver(everyday, "2026-11-04", -3000, TransactionStatus.PENDING, "Corner Grocery", null);
        categories.setHand(pending, groceries);
        transfers.recognise();
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345), expense("e2", "2026-11-07", 1000)),
                LocalDate.of(2026, 11, 1), Removal.GUARDED);
        categories.setHand(storedId(bookkeeping, "e1"), groceries);
        categories.setHand(storedId(bookkeeping, "e2"), groceries);
        assertThat(spent(groceries, "2026-11")).as("both expenses count before one is removed").isEqualTo(3345);
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345)), LocalDate.of(2026, 11, 1), Removal.GUARDED);

        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(out).query(Integer.class).single()).isEqualTo(1);
        assertThat(spent(groceries, "2026-11")).as("the removed expense adds nothing any more").isEqualTo(2345);
        assertThat(spending.spent(NOVEMBER)).as("the transfer has no category and the pending row no weight").containsOnlyKeys(groceries);
    }

    private static DeliveredTransaction expense(String reference, String day, long cents) {
        return new DeliveredTransaction(LocalDate.parse(day), null, -cents, "EUR", "Corner Grocery", null, "Fictional private expense",
                TransactionStatus.BOOKED, reference, "raw " + reference);
    }

    private long storedId(Account account, String reference) {
        return jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(account.id(), reference).query(Long.class)
                .single();
    }

    @Test
    void aThreePartSplitAddsEachPartToItsOwnCategoryToTheCent() {
        long payment = book(everyday, "2026-11-03", -10001, groceries);
        categories.setSplit(payment, List.of(new SplitParts.Row(String.valueOf(groceries), "33.34", ""),
                new SplitParts.Row(String.valueOf(shopping), "33.33", ""), new SplitParts.Row(String.valueOf(eatingOut), "33.34", "")));

        assertThat(spent(groceries, "2026-11")).isEqualTo(3334);
        assertThat(spent(shopping, "2026-11")).isEqualTo(3333);
        assertThat(spent(eatingOut, "2026-11")).isEqualTo(3334);
        assertThat(spending.spent(NOVEMBER).values().stream().mapToLong(Long::longValue).sum()).isEqualTo(10001);
    }

    @Test
    void anArchivedPrivateAccountAndTheBookkeepingAccountCountAndABusinessAccountDoesNot() {
        Account old = accounts.addManual("Old", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        book(old, "2026-11-03", -1000, groceries);
        accounts.archive(old.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345)), LocalDate.of(2026, 11, 1), Removal.GUARDED);
        categories.setHand(storedId(bookkeeping, "e1"), groceries);
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long business = deliver(company, "2026-11-08", -9900, TransactionStatus.BOOKED, "Example Telecom", null);
        categories.setHand(business, eatingOut);

        assertThat(spent(groceries, "2026-11")).isEqualTo(3345);
        assertThat(spent(eatingOut, "2026-11")).isZero();
        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys(groceries);
    }

    @Test
    void rowsAreCountedInTheMonthTheyAreBookedInAndBothEndsOfTheMonthBelongToIt() {
        book(everyday, "2026-10-31", -100, groceries);
        book(everyday, "2026-11-01", -200, groceries);
        book(everyday, "2026-11-30", -400, groceries);
        book(everyday, "2026-12-01", -800, groceries);

        assertThat(spent(groceries, "2026-11")).isEqualTo(600);
    }

    // ----- rule 1

    @Test
    void aRefundLowersItsCategoryAndIncomeIsLeftOutWhateverItsCategory() {
        income.create("Monthly subsidy", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", "NL53SHOP0000000103");
        book(everyday, "2026-11-03", -5000, groceries);
        long refund = deliver(everyday, "2026-11-09", 1234, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setHand(refund, groceries);
        long subsidy = deliver(everyday, "2026-11-10", 123456, TransactionStatus.BOOKED, "Example Client BV", "NL53SHOP0000000103");
        categories.setHand(subsidy, groceries);
        long uncategorisedSubsidy = deliver(everyday, "2026-11-11", 50000, TransactionStatus.BOOKED, "Example Client BV", "NL53SHOP0000000103");
        long otherIncome = deliver(everyday, "2026-11-12", 2500, TransactionStatus.BOOKED, "Robin Example", null);

        Spending result = spending.spending(NOVEMBER, NOVEMBER);

        assertThat(result.spent(NOVEMBER)).as("the refund lowers groceries; income and other income are in no category's spending")
                .containsOnly(java.util.Map.entry(groceries, 5000L - 1234));
        assertThat(result.leftOut(NOVEMBER)).extracting(LeftOut::transactionId, LeftOut::categoryId, LeftOut::cents)
                .containsExactlyInAnyOrder(org.assertj.core.api.Assertions.tuple(subsidy, groceries, 123456L),
                        org.assertj.core.api.Assertions.tuple(uncategorisedSubsidy, null, 50000L),
                        org.assertj.core.api.Assertions.tuple(otherIncome, null, 2500L));
    }

    @Test
    void aSplitIncomeRowIsLeftOutOfEveryPartsCategoryAndASplitRefundLowersEachPart() {
        income.create("Monthly subsidy", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", "NL53SHOP0000000103");
        long subsidy = deliver(everyday, "2026-11-10", 10000, TransactionStatus.BOOKED, "Example Client BV", "NL53SHOP0000000103");
        categories.setSplit(subsidy, List.of(new SplitParts.Row(String.valueOf(groceries), "60.00", ""),
                new SplitParts.Row(String.valueOf(shopping), "40.00", "")));
        long refund = deliver(everyday, "2026-11-11", 1000, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(refund, List.of(new SplitParts.Row(String.valueOf(groceries), "6.00", ""),
                new SplitParts.Row(String.valueOf(shopping), "4.00", "")));

        Spending result = spending.spending(NOVEMBER, NOVEMBER);

        assertThat(result.spent(NOVEMBER)).containsOnly(java.util.Map.entry(groceries, -600L), java.util.Map.entry(shopping, -400L));
        assertThat(result.leftOut(NOVEMBER)).extracting(LeftOut::categoryId, LeftOut::cents)
                .containsExactlyInAnyOrder(org.assertj.core.api.Assertions.tuple(groceries, 6000L),
                        org.assertj.core.api.Assertions.tuple(shopping, 4000L));
    }

    @Test
    void aCategoryWithOnlyUnlinkedIncomingMoneyHasANegativeSpentFigure() {
        long payment = deliver(everyday, "2026-11-09", 2500, TransactionStatus.BOOKED, "Robin Example", null);
        categories.setHand(payment, housing);

        assertThat(spent(housing, "2026-11")).isEqualTo(-2500);
    }

    @Test
    void aPositiveUncategorisedBookkeepingRowIsARefundInNoCategory() {
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(LocalDate.of(2026, 11, 6), null, 1500, "EUR",
                "Corner Grocery", null, "Fictional refund", TransactionStatus.BOOKED, "r1", "raw r1")), LocalDate.of(2026, 11, 1), Removal.GUARDED);

        assertThat(spending.spent(NOVEMBER)).hasSize(1).containsEntry(null, -1500L);
        assertThat(spending.spending(NOVEMBER, NOVEMBER).leftOut(NOVEMBER)).isEmpty();
    }

    // ----- a range

    @Test
    void aRangeOfMonthsIsReadInOneGoAndEachMonthHoldsItsOwnSums() {
        book(everyday, "2025-11-15", -100, groceries);
        book(everyday, "2026-05-15", -200, groceries);
        book(everyday, "2026-11-15", -400, groceries);
        book(everyday, "2026-11-16", -800, shopping);
        book(everyday, "2025-10-31", -1600, groceries);

        Spending result = spending.spending(NOVEMBER.minusMonths(12), NOVEMBER);

        assertThat(result.spent(YearMonth.of(2025, 11))).containsOnly(java.util.Map.entry(groceries, 100L));
        assertThat(result.spent(YearMonth.of(2026, 5))).containsOnly(java.util.Map.entry(groceries, 200L));
        assertThat(result.spent(NOVEMBER)).containsOnly(java.util.Map.entry(groceries, 400L), java.util.Map.entry(shopping, 800L));
        assertThat(result.spent(YearMonth.of(2026, 1))).isEmpty();
        assertThat(result.spent(YearMonth.of(2025, 10))).as("outside the range").isEmpty();
    }

    @Test
    void readingDoesNotWriteAnything() {
        book(everyday, "2026-11-15", -400, groceries);
        String before = jdbc.sql("select count(*) || '/' || coalesce(sum(amount_cents), 0) from transactions").query(String.class).single();

        spending.spending(NOVEMBER.minusMonths(12), NOVEMBER);

        assertThat(jdbc.sql("select count(*) || '/' || coalesce(sum(amount_cents), 0) from transactions").query(String.class).single())
                .isEqualTo(before);
    }

    @Test
    void rowsInTheLeaveOutSetAreLeftOutWithAllTheirPartsAndNothingElseChanges() {
        long plain = book(everyday, "2026-11-03", -5000, groceries);
        long kept = book(everyday, "2026-11-04", -700, groceries);
        long split = book(everyday, "2026-11-05", -10001, groceries);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(groceries), "50.01", ""),
                new SplitParts.Row(String.valueOf(shopping), "50.00", "")));

        Spending all = spending.spending(NOVEMBER, NOVEMBER);
        Spending without = spending.spending(NOVEMBER, NOVEMBER, java.util.Set.of(plain, split));

        assertThat(spending.spending(NOVEMBER, NOVEMBER, java.util.Set.of()).spent()).as("an empty set is the plain reading")
                .isEqualTo(all.spent());
        assertThat(all.spent(NOVEMBER)).containsOnly(java.util.Map.entry(groceries, 5000L + 700 + 5001),
                java.util.Map.entry(shopping, 5000L));
        assertThat(without.spent(NOVEMBER)).as("the plain row and every part of the split row are gone")
                .containsOnly(java.util.Map.entry(groceries, 700L));
        assertThat(kept).isPositive();
    }

    // ----- advances (issue #156)

    private static SplitParts.Row advanced(String person, String amount) {
        return new SplitParts.Row("", person, amount, "");
    }

    /** The -90.00 dinner: 30.00 in Eating out and 30.00 advanced for each of two people. */
    private long dinner() {
        long id = book(everyday, "2026-11-10", -9000, null);
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(eatingOut), "30.00", ""), advanced("Robin Example", "30.00"),
                advanced("Alex Sample", "")));
        return id;
    }

    private void payBack(long dinner, long cents, String day) {
        long back = deliver(everyday, day, cents, TransactionStatus.BOOKED, "Robin Example", "NL80SHOP0000000102");
        long advance = jdbc.sql("select id from split_advance where transaction_id = ? and position = 1").param(dinner).query(Long.class).single();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, ?, '2026-11-21T10:00:00Z')")
                .params(advance, back, cents).update();
    }

    @Test
    void theAdvancedPartsOfASplitAreNotSpendingOnlyTheCategoryPartIs() {
        dinner();

        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys(eatingOut).containsEntry(eatingOut, 3000L);
    }

    // ----- a repayment larger than what it pays back (issue #518)

    @Test
    void theRestOfAPartlyLinkedRepaymentWithACategoryIsARefundOfThatSizeAndAWhollyLinkedOneCountsNothing() {
        long dinner = dinner();
        long back = deliver(everyday, "2026-11-20", 5000, TransactionStatus.BOOKED, "Robin Example", "NL80SHOP0000000102");
        categories.setHand(back, eatingOut);
        long advance = jdbc.sql("select id from split_advance where transaction_id = ? and position = 1").param(dinner).query(Long.class).single();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 3000, '2026-11-21T10:00:00Z')")
                .params(advance, back).update();

        assertThat(spending.spent(NOVEMBER)).as("3000 of the dinner, less the 20.00 that is left of the money").containsOnlyKeys(eatingOut)
                .containsEntry(eatingOut, 1000L);

        jdbc.sql("update transactions set amount_cents = 3000 where id = ?").param(back).update();

        assertThat(spending.spent(NOVEMBER)).as("wholly linked: not a refund").containsEntry(eatingOut, 3000L);
    }

    @Test
    void theRestOfAPartlyLinkedRepaymentWithNoCategoryIsLeftOutAsIncomeWithItsSize() {
        long dinner = dinner();
        long back = deliver(everyday, "2026-11-20", 5000, TransactionStatus.BOOKED, "Robin Example", "NL80SHOP0000000102");
        long advance = jdbc.sql("select id from split_advance where transaction_id = ? and position = 1").param(dinner).query(Long.class).single();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 3000, '2026-11-21T10:00:00Z')")
                .params(advance, back).update();

        SpendingService.Spending month = spending.spending(java.time.YearMonth.of(2026, 11), java.time.YearMonth.of(2026, 11));

        assertThat(month.leftOut(NOVEMBER)).singleElement().satisfies(row -> {
            assertThat(row.transactionId()).isEqualTo(back);
            assertThat(row.cents()).isEqualTo(2000);
        });
        assertThat(month.spent(NOVEMBER)).containsOnlyKeys(eatingOut);
    }

    // ----- written-off advances (issue #517)

    private long otherCategory() {
        return categories.categories().stream().filter(c -> c.id() != eatingOut && c.appliesTo(finances.accounts.Scope.PRIVATE)).findFirst().orElseThrow().id();
    }

    private void writeOff(long dinner, int position, long category) {
        long advance = jdbc.sql("select id from split_advance where transaction_id = ? and position = ?").params(dinner, position).query(Long.class).single();
        jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (?, ?, '2026-11-25T10:00:00Z')").params(advance, category).update();
    }

    @Test
    void aWrittenOffAdvanceCountsAsSpendingInItsCategoryInTheMonthOfTheAdvance() {
        long dinner = dinner();
        long other = otherCategory();
        writeOff(dinner, 1, other);

        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys(eatingOut, other).containsEntry(eatingOut, 3000L).containsEntry(other, 3000L);
        assertThat(spending.spent(java.time.YearMonth.of(2026, 12))).as("not in the month it was written off").isEmpty();
    }

    @Test
    void aPartlyRepaidThenWrittenOffAdvanceCountsOnlyWhatWasStillOpen() {
        long dinner = dinner();
        long other = otherCategory();
        payBack(dinner, 1200, "2026-11-20");
        writeOff(dinner, 1, other);

        assertThat(spending.spent(NOVEMBER)).containsEntry(other, 1800L).containsEntry(eatingOut, 3000L);
    }

    @Test
    void aWrittenOffAdvanceCountsNothingMoreWhenItWasRepaidInFullAndNothingWhenItsTransactionIsATransfer() {
        long dinner = dinner();
        long other = otherCategory();
        payBack(dinner, 3000, "2026-11-20");
        writeOff(dinner, 1, other);
        writeOff(dinner, 2, other);

        assertThat(spending.spent(NOVEMBER)).containsEntry(other, 3000L).as("only the second advance: the first one was repaid in full").hasSize(2);

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(dinner).update();

        assertThat(spending.spent(NOVEMBER)).isEmpty();
    }

    @Test
    void aSplitMadeOnlyOfAdvancesCountsNothing() {
        long id = book(everyday, "2026-11-10", -6000, null);
        categories.setSplit(id, List.of(advanced("Robin Example", "30.00"), advanced("Alex Sample", "")));

        assertThat(spending.spent(NOVEMBER)).isEmpty();
    }

    @Test
    void aLinkedRepaymentIsNotARefundInItsCategoryNorInNoCategoryAndIsNotOtherIncomeEither() {
        long dinner = dinner();
        payBack(dinner, 3000, "2026-11-20");

        Spending range = spending.spending(NOVEMBER, NOVEMBER);

        assertThat(range.spent(NOVEMBER)).containsOnlyKeys(eatingOut).containsEntry(eatingOut, 3000L);
        assertThat(range.leftOut()).as("it is not left out as income either: it is no income").isEmpty();
    }

    @Test
    void aRepaymentThatIsNotLinkedIsStillARefundOrIncomeAsBefore() {
        dinner();
        long back = deliver(everyday, "2026-11-20", 3000, TransactionStatus.BOOKED, "Robin Example", "NL80SHOP0000000102");
        categories.setHand(back, eatingOut);

        assertThat(spent(eatingOut, "2026-11")).as("30.00 less 30.00 refunded").isZero();
    }

    @Test
    void aSplitWithAdvancesOnABusinessAccountIsRefusedSoItsSpendingIsUntouched() {
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long id = deliver(company, "2026-11-10", -9000, TransactionStatus.BOOKED, "Example Client BV", null);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> categories.setSplit(id, List.of(advanced("Robin Example", "30.00"), advanced("Alex Sample", ""))))
                .isInstanceOf(CategoryException.class);

        assertThat(spending.spent(NOVEMBER)).isEmpty();
        assertThat(jdbc.sql("select count(*) from split_advance").query(Long.class).single()).isZero();
    }

    // ----- a part of a split without a category (issue #258)

    private static SplitParts.Row noCategory(String amount) {
        return new SplitParts.Row(SplitParts.NO_CATEGORY, "", amount, "");
    }

    @Test
    void aNoCategoryPartOfASplitCountsInNoCategoryAndTheOtherPartsInTheirCategories() {
        long id = book(everyday, "2026-11-10", -9000, null);
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(groceries), "50.00", ""), noCategory("30.00"),
                new SplitParts.Row(String.valueOf(shopping), "", "")));

        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys(groceries, null, shopping).containsEntry(groceries, 5000L).containsEntry(null, 3000L)
                .containsEntry(shopping, 1000L);
    }

    @Test
    void aSplitMadeOnlyOfNoCategoryPartsCountsTheWholeAmountInNoCategory() {
        long id = book(everyday, "2026-11-10", -6000, null);
        categories.setSplit(id, List.of(noCategory("20.00"), noCategory("")));

        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys((Long) null).containsEntry(null, 6000L);
    }

    @Test
    void aNoCategoryPartOnIncomingMoneyLowersNoCategoryLikeARefund() {
        long expense = book(everyday, "2026-11-05", -4000, null);
        long refund = deliver(everyday, "2026-11-12", 1500, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(refund, List.of(noCategory("5.00"), new SplitParts.Row(String.valueOf(groceries), "", "")));

        assertThat(spending.spent(NOVEMBER)).containsEntry(null, 3500L).containsEntry(groceries, -1000L);
        assertThat(expense).isPositive();
    }

    @Test
    void aNoCategoryPartAddsNothingWhenTheRowIsNotCountedAndRemovingTheSplitTakesItAway() {
        long id = book(everyday, "2026-11-10", -9000, groceries);
        categories.setSplit(id, List.of(noCategory("30.00"), new SplitParts.Row(String.valueOf(shopping), "", "")));
        assertThat(spending.spent(NOVEMBER)).containsEntry(null, 3000L).containsEntry(shopping, 6000L).doesNotContainKey(groceries);

        categories.removeSplit(id);

        assertThat(spending.spent(NOVEMBER)).containsOnlyKeys(groceries).containsEntry(groceries, 9000L);
        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isZero();
    }
}
