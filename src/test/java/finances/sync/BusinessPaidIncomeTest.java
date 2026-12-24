package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeSource;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Rhythm;
import finances.money.YearlyReview;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The expenses the business paid for the owner count as spending and as income (issue #296): the monthly review keeps the savings
 * amount, the yearly review lists the built-in source, a removed expense counts for neither, and no headline number moves. Fictional data only.
 */
class BusinessPaidIncomeTest {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    @TempDir
    Path folder;

    BankHarness h;
    SpendingService spending;
    MonthlyReviewService monthly;
    YearlyReviewService yearly;
    HeadlineService headlines;
    Account bookkeeping;
    int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2026-12-01T12:00:00Z"));
        spending = new SpendingService(h.jdbc, h.income);
        BudgetService budgets = new BudgetService(h.jdbc, h.clock, h.manager, h.accounts, h.transactions, 80, spending);
        monthly = new MonthlyReviewService(h.income, spending, budgets, h.transactions, h.accounts, h.categories,
                new Bills(h.fixedCosts, new finances.accounts.ReservationService(h.jdbc, h.clock, h.accounts, h.transactions)));
        yearly = new YearlyReviewService(h.income, spending, budgets, h.accounts, h.categories, monthly);
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        AfterTaxService afterTax = new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5)),
                new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
        headlines = new HeadlineService(h.accounts, freshness, afterTax, new finances.accounts.ReservationService(h.jdbc, h.clock, h.accounts, h.transactions));

        Account everyday = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        h.accounts.addBalance(everyday.id(), Money.parse("2000.00"), LocalDate.parse("2026-11-30"));
        h.income.create("Monthly subsidy", IncomeKind.REPEATING, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.of(2026, 1, 28), null,
                "Example Client BV", "NL10SHOP0000000101");
        bank(everyday, "2026-11-28", 100_000, "Example Client BV", "NL10SHOP0000000101");
        bank(everyday, "2026-11-12", -2_000, "Example Gym", null);
        bookkeeping = h.accounts.ensureBookkeepingAccount();
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private void bank(Account account, String day, long cents, String counterparty, String iban) {
        String reference = "bank-" + (++references);
        h.transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
    }

    /** The answer of the source: what is stored as the bookkeeping account's expenses; {@code amountCents} as the source gives it. */
    private void expenses(PrivateExpense... listed) {
        h.transactions.deliverFromBookkeeping(bookkeeping.id(), java.util.Arrays.stream(listed).map(e -> new DeliveredTransaction(e.bookingDate(), null,
                -e.amountCents(), "EUR", e.counterparty(), e.counterpartyIban(), e.description(), TransactionStatus.BOOKED, e.id(), e.raw())).toList(),
                LocalDate.of(2026, 1, 1), Removal.CONFIRMED);
        h.income.ensureBusinessPaidSource();
        h.transfers.recognise();
    }

    private static PrivateExpense expense(String id, String day, long cents, String iban) {
        return new PrivateExpense(id, LocalDate.parse(day), cents, "Corner Grocery", iban, "Fictional purchase", null, "{}");
    }

    private IncomeMonth.SourceMonth paid(YearMonth month) {
        return h.income.month(month).sources().stream().filter(s -> s.source().builtIn()).findFirst().orElseThrow();
    }

    @Test
    void aCompanyCardPurchaseRaisesIncomeAndSpendingByTheSameAmountAndLeavesTheSavingsAmountAlone() {
        h.income.ensureBusinessPaidSource();
        var before = monthly.review(NOVEMBER, Map.of()).result();

        expenses(expense("exp-1", "2026-11-15", 1_234, null));
        var after = monthly.review(NOVEMBER, Map.of()).result();

        assertThat(after.savingsCents()).isEqualTo(before.savingsCents());
        assertThat(after.incomeCents()).isEqualTo(before.incomeCents() + 1_234);
        assertThat(after.totalSpentCents()).isEqualTo(before.totalSpentCents() + 1_234);
        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(1_234);
    }

    @Test
    void aRefundLowersBothSides() {
        expenses(expense("exp-1", "2026-11-15", 1_234, null));
        var before = monthly.review(NOVEMBER, Map.of()).result();

        expenses(expense("exp-1", "2026-11-15", 1_234, null), expense("exp-2", "2026-11-20", -200, null));
        var after = monthly.review(NOVEMBER, Map.of()).result();

        assertThat(after.savingsCents()).isEqualTo(before.savingsCents());
        assertThat(after.incomeCents()).isEqualTo(before.incomeCents() - 200);
        assertThat(after.totalSpentCents()).isEqualTo(before.totalSpentCents() - 200);
        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(1_034);
    }

    @Test
    void anExpenseThatIsMarkedRemovedCountsForNeitherSide() {
        expenses(expense("exp-1", "2026-11-15", 1_234, null), expense("exp-2", "2026-11-16", 500, null));
        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(1_734);
        long spentBefore = spending.spent(NOVEMBER).values().stream().mapToLong(Long::longValue).sum();

        h.jdbc.sql("update transactions set no_longer_reported_at = '2026-11-30T10:00:00Z' where reference = 'exp-2'").update();

        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(1_234);
        assertThat(spending.spent(NOVEMBER).values().stream().mapToLong(Long::longValue).sum()).isEqualTo(spentBefore - 500);
    }

    @Test
    void anExpenseCountsForItsBookingMonthOnly() {
        expenses(expense("exp-1", "2026-10-31", 1_000, null), expense("exp-2", "2026-12-01", 2_000, null));

        assertThat(paid(NOVEMBER).received().cents()).isZero();
        assertThat(paid(YearMonth.of(2026, 10)).received().cents()).isEqualTo(1_000);
        assertThat(paid(YearMonth.of(2026, 12)).received().cents()).isEqualTo(2_000);
    }

    @Test
    void theYearlyReviewListsTheSourceWithWhatItReceived() {
        expenses(expense("exp-1", "2026-11-15", 1_234, null), expense("exp-2", "2026-10-15", 1_000, null),
                expense("exp-3", "2026-11-18", 5_000, "NL51XMPL0000000001"));

        YearlyReview.Result result = yearly.review(2026, Map.of()).result();

        assertThat(result.sources()).filteredOn(line -> line.name().equals(finances.accounts.IncomeService.BUSINESS_PAID_NAME))
                .singleElement().satisfies(line -> assertThat(line.receivedCents()).as("the transfer is not income of the source").isEqualTo(2_234));
        assertThat(result.months()).filteredOn(m -> m.month().equals(NOVEMBER)).singleElement()
                .satisfies(m -> assertThat(m.incomeCents()).isEqualTo(100_000 + 1_234));
    }

    @Test
    void noHeadlineNumberOrBalanceMovesWhenExpensesAreStored() {
        var headlineBefore = headlines.headlines().privateNumber().result().total();
        var balancesBefore = h.accounts.list(false).stream().map(s -> s.account().id() + ":" + s.latest()).toList();

        expenses(expense("exp-1", "2026-11-15", 1_234, null), expense("exp-2", "2026-11-20", -200, null),
                expense("exp-3", "2026-11-18", 5_000, "NL51XMPL0000000001"));

        assertThat(headlines.headlines().privateNumber().result().total()).isEqualTo(headlineBefore);
        assertThat(h.accounts.list(false).stream().map(s -> s.account().id() + ":" + s.latest()).toList()).isEqualTo(balancesBefore);
        IncomeSource source = h.income.sources().stream().filter(IncomeSource::builtIn).findFirst().orElseThrow();
        assertThat(source.name()).isEqualTo(finances.accounts.IncomeService.BUSINESS_PAID_NAME);
    }

    @Test
    void moneyPaidBackToTheBusinessLowersTheIncomeFromTheBusinessAndIsNoSpending() {
        h.ownIbans.add("NL94XMPL0000000003", "Business current", Scope.BUSINESS);
        Account everyday = h.accounts.list(false).stream().map(s -> s.account()).filter(a -> a.name().equals("Everyday")).findFirst().orElseThrow();
        var before = monthly.review(NOVEMBER, Map.of()).result();

        expenses(expense("exp-1", "2026-11-15", 10_000, null));
        var purchase = monthly.review(NOVEMBER, Map.of()).result();
        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(10_000);
        assertThat(purchase.totalSpentCents()).isEqualTo(before.totalSpentCents() + 10_000);

        bank(everyday, "2026-11-20", -10_000, "Example Client BV", "NL94XMPL0000000003");
        h.transfers.recognise();
        var repaid = monthly.review(NOVEMBER, Map.of()).result();

        assertThat(paid(NOVEMBER).received().cents()).as("a repaid company-card purchase nets to zero income").isZero();
        assertThat(repaid.totalSpentCents()).as("and keeps its spending").isEqualTo(before.totalSpentCents() + 10_000);
        assertThat(repaid.incomeCents()).isEqualTo(before.incomeCents());
    }

    @Test
    void aPaymentToTheBusinessMarkedNotATransferIsSpendingOnceAndDoesNotLowerTheIncomeAsWell() {
        h.ownIbans.add("NL94XMPL0000000003", "Business current", Scope.BUSINESS);
        Account everyday = h.accounts.list(false).stream().map(s -> s.account()).filter(a -> a.name().equals("Everyday")).findFirst().orElseThrow();
        expenses(expense("exp-1", "2026-11-15", 10_000, null));
        var before = monthly.review(NOVEMBER, Map.of()).result();
        bank(everyday, "2026-11-20", -10_000, "Example Client BV", "NL94XMPL0000000003");
        h.transfers.recognise();
        long id = h.jdbc.sql("select id from transactions where booking_date = '2026-11-20' and amount_cents = -10000").query(Long.class).single();

        h.transfers.markNotTransfer(id);
        var marked = monthly.review(NOVEMBER, Map.of()).result();

        assertThat(marked.totalSpentCents()).as("it is spending").isEqualTo(before.totalSpentCents() + 10_000);
        assertThat(marked.incomeCents()).as("and the income stays").isEqualTo(before.incomeCents());
        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(10_000);

        h.transfers.undoChoice(id);
        assertThat(paid(NOVEMBER).received().cents()).as("a transfer again: paid back, no spending").isZero();
        assertThat(monthly.review(NOVEMBER, Map.of()).result().totalSpentCents()).isEqualTo(before.totalSpentCents());
    }

    @Test
    void moneyPaidToAPrivateAccountOrOutsideTheBusinessIsNotPaidBack() {
        h.ownIbans.add("NL24XMPL0000000002", "Rainy day", Scope.PRIVATE);
        Account everyday = h.accounts.list(false).stream().map(s -> s.account()).filter(a -> a.name().equals("Everyday")).findFirst().orElseThrow();
        expenses(expense("exp-1", "2026-11-15", 10_000, null));

        bank(everyday, "2026-11-20", -3_000, "Rainy day", "NL24XMPL0000000002");
        bank(everyday, "2026-11-21", -2_000, "Corner Grocery", "NL10SHOP0000000101");
        bank(everyday, "2026-12-02", 0 - 1_000, "Corner Grocery", "NL94XMPL0000000003");
        h.transfers.recognise();

        assertThat(paid(NOVEMBER).received().cents()).isEqualTo(10_000);
    }
}
