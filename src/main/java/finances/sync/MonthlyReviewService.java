package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCostBasis;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryService;
import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.MonthlyReview;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The monthly review of the private scope (issue #120, {@code docs/decisions/120-monthly-review.md}): gathers the facts from
 * {@link IncomeService}, {@link SpendingService}, {@link BudgetService}, {@link TransactionService} and {@link AccountService} and hands
 * them to {@link MonthlyReview}, where the averages, the biggest changes, the savings rate and the question "is this month's data
 * complete" are decided. It decides only <i>which</i> facts count, always from the same sources as the pages that show them, so every
 * figure adds up from the transactions page with the same filters. Read only: it stores nothing and logs nothing (hard rule 11).
 */
@Service
public class MonthlyReviewService {

    private final IncomeService income;
    private final SpendingService spending;
    private final BudgetService budgets;
    private final TransactionService transactions;
    private final AccountService accounts;
    private final CategoryService categories;

    MonthlyReviewService(IncomeService income, SpendingService spending, BudgetService budgets, TransactionService transactions,
            AccountService accounts, CategoryService categories) {
        this.income = income;
        this.spending = spending;
        this.budgets = budgets;
        this.transactions = transactions;
        this.accounts = accounts;
        this.categories = categories;
    }

    /**
     * One reviewed month.
     *
     * @param result what {@link MonthlyReview} says: lines, average, biggest changes, savings, and the accounts that make it incomplete
     * @param income the month's income as the income page shows it
     * @param bookedInOtherMonth the payments that count for this month but were booked in another one
     * @param countsForOtherMonth the payments booked in this month that count for the month before or after
     * @param leftOut the incoming rows rule 1 left out of the month's spending because they are income
     * @param budgets the budgets of the month: limit as it was then, spent, over or within
     * @param reviewInbox how many transactions of the month still wait in the review inbox
     * @param basis what the figures rest on (hard rule 9): the private accounts and the private-expenses account, and their oldest delivery
     * @param soFar the month is still running: it is compared with the same part of the months before it
     * @param behind the counterparties behind each of the biggest changes, by category
     */
    public record Review(YearMonth month, MonthlyReview.Result result, IncomeMonth income, List<IncomeMonth.Received> bookedInOtherMonth,
            List<IncomeMonth.Received> countsForOtherMonth, List<SpendingService.LeftOut> leftOut, BudgetService.BudgetMonth budgets,
            long reviewInbox, Optional<FixedCostBasis> basis, boolean soFar, Map<Long, List<MonthlyReview.PayeeLine>> behind) {

        /** The counterparties behind the change of a category (one of {@code result.changes()}), the one that did most first. */
        public List<MonthlyReview.PayeeLine> behind(long categoryId) {
            return behind.getOrDefault(categoryId, List.of());
        }

        /** The incoming rows rule 1 left out of one category's spending ({@code null}: no category). */
        public List<SpendingService.LeftOut> leftOut(Long categoryId) {
            return leftOut.stream().filter(row -> Objects.equals(row.categoryId(), categoryId)).toList();
        }

        /** How many rows of "other income" wait for a link to a source. */
        public int otherIncomeCount() {
            return income.other().size();
        }
    }

    /** The calendar month of today in the application's own time zone. */
    public YearMonth thisMonth() {
        return budgets.thisMonth();
    }

    /** The spending of the running month, compared with the same part of the months before; {@code any} is false without a single booked row. */
    public record SoFar(YearMonth month, MonthlyReview.Spending spending, boolean any, Optional<FixedCostBasis> basis,
            List<MonthlyReview.Gap> gaps) {
    }

    /**
     * One category of one month, down to its payments. {@code categoryId} is null for "no category". {@code payees} are the counterparties
     * with a payment in the month, the largest first; {@code behind} the ones that made the difference, a missing one included.
     */
    public record CategoryMonth(YearMonth month, Long categoryId, String name, boolean archived, int averageMonths, MonthlyReview.Line line,
            List<PayeeMonth> payees, List<MonthlyReview.PayeeLine> behind, List<SpendingService.LeftOut> leftOut, Optional<FixedCostBasis> basis,
            boolean soFar, List<MonthlyReview.Gap> gaps) {
    }

    /** A counterparty with its payments of the month, the newest first. */
    public record PayeeMonth(MonthlyReview.PayeeLine line, List<SpendingService.Payment> payments) {
    }

    /** What was spent so far in the running month (Today); {@code stale} as in {@link #review}. */
    public SoFar soFar(Map<Long, Freshness.Stale> stale) {
        YearMonth month = thisMonth();
        Optional<YearMonth> start = historyStart();
        SpendingService.Spending spent = spending.spendingThrough(month.minusMonths(MonthlyReview.AVERAGE_MONTHS), month,
                MonthlyReview.comparedThrough(month, accounts.today()));
        return new SoFar(month, MonthlyReview.spending(month, start, categoryFacts(spent), facts(null, "", false, spent)), start.isPresent(),
                budgets.basis(), gaps(month, budgets.basis(), stale));
    }

    /** One category of a month up to the current one with its counterparties and payments; empty when there is no such category. */
    public Optional<CategoryMonth> category(YearMonth month, Long categoryId, Map<Long, Freshness.Stale> stale) {
        Optional<Category> category = categoryId == null ? Optional.empty()
                : categories.categories().stream().filter(c -> c.id() == categoryId).findFirst();
        if (categoryId != null && category.isEmpty()) {
            return Optional.empty();
        }
        SpendingService.Payments payments = payments(month);
        String name = category.map(Category::name).orElse("");
        boolean archived = category.map(Category::archived).orElse(false);
        MonthlyReview.Spending spent = MonthlyReview.spending(month, historyStart(), List.of(),
                facts(categoryId, name, archived, payments.spending()));
        MonthlyReview.Line line = spent.noCategory();
        List<PayeeMonth> payees = new ArrayList<>();
        List<MonthlyReview.PayeeLine> all = new ArrayList<>();
        for (SpendingService.Payee payee : payments.payees(categoryId)) {
            MonthlyReview.PayeeLine compared = MonthlyReview.payees(List.of(facts(payee)), month, spent.averageMonths()).getFirst();
            all.add(compared);
            List<SpendingService.Payment> inMonth = payee.payments().stream().filter(p -> YearMonth.from(p.booked()).equals(month)).toList();
            if (!inMonth.isEmpty()) {
                payees.add(new PayeeMonth(compared, inMonth));
            }
        }
        payees.sort(Comparator.comparingLong((PayeeMonth payee) -> payee.line().spentCents()).reversed()
                .thenComparing(payee -> payee.line().name()));
        return Optional.of(new CategoryMonth(month, categoryId, name, archived, spent.averageMonths(), line, List.copyOf(payees),
                MonthlyReview.behind(line.differenceCents().orElse(0), all),
                payments.leftOut().stream().filter(row -> YearMonth.from(row.booked()).equals(month) && Objects.equals(row.categoryId(), categoryId)).toList(),
                budgets.basis(), month.equals(thisMonth()), gaps(month, budgets.basis(), stale)));
    }

    private List<MonthlyReview.Gap> gaps(YearMonth month, Optional<FixedCostBasis> basis, Map<Long, Freshness.Stale> stale) {
        return MonthlyReview.gaps(month, accountFacts(month, basis, stale), accounts.zone(), runningOn(month));
    }

    /**
     * The accounts of one month. The private-expenses source always delivers from the first of January of last year on, so in the running month
     * a first expense halfway is the first there was, not a late start.
     */
    private List<MonthlyReview.AccountFacts> accountFacts(YearMonth month, Optional<FixedCostBasis> basis, Map<Long, Freshness.Stale> stale) {
        List<MonthlyReview.AccountFacts> facts = accountFacts(basis, stale);
        if (!month.equals(thisMonth())) {
            return facts;
        }
        return facts.stream().map(account -> accounts.get(account.id()).source() == Source.BOOKKEEPING
                ? new MonthlyReview.AccountFacts(account.id(), account.name(), account.stale(), account.delivered(), Optional.empty()) : account).toList();
    }

    /** Today for the running month; empty for a month that is over. */
    private Optional<LocalDate> runningOn(YearMonth month) {
        return month.equals(thisMonth()) ? Optional.of(accounts.today()) : Optional.empty();
    }

    private SpendingService.Payments payments(YearMonth month) {
        return spending.payments(month.minusMonths(MonthlyReview.AVERAGE_MONTHS), month, MonthlyReview.comparedThrough(month, accounts.today()));
    }

    /** What a counterparty was paid per month, as spending: minus the signed amounts. */
    private static MonthlyReview.PayeeFacts facts(SpendingService.Payee payee) {
        Map<YearMonth, Long> byMonth = new HashMap<>();
        payee.payments().forEach(payment -> byMonth.merge(YearMonth.from(payment.booked()), Math.negateExact(payment.cents()), Math::addExact));
        return new MonthlyReview.PayeeFacts(payee.name(), byMonth);
    }

    private List<MonthlyReview.CategoryFacts> categoryFacts(SpendingService.Spending spent) {
        return categories.categories().stream().map(category -> facts(category.id(), category.name(), category.archived(), spent)).toList();
    }

    /**
     * The review of a month up to the current one. The current month is compared with the same part of the months before it. {@code stale} is
     * the stale reason of every account the figures rest on, by account id (the page works it out the way the budgets page does).
     */
    public Review review(YearMonth month, Map<Long, Freshness.Stale> stale) {
        IncomeMonth incomeOfMonth = income.month(month);
        SpendingService.Payments payments = payments(month);
        SpendingService.Spending spent = payments.spending();
        boolean soFar = month.equals(thisMonth());
        Optional<FixedCostBasis> basis = budgets.basis();
        MonthlyReview.Facts input = new MonthlyReview.Facts(month, historyStart(), categoryFacts(spent), facts(null, "", false, spent),
                incomeOfMonth.allIncome().cents(), accountFacts(month, basis, stale), accounts.zone());
        MonthlyReview.Result result = MonthlyReview.review(input, runningOn(month));
        Map<Long, List<MonthlyReview.PayeeLine>> behind = new HashMap<>();
        for (MonthlyReview.Change change : result.changes()) {
            List<MonthlyReview.PayeeFacts> payees = payments.payees(change.categoryId()).stream().map(MonthlyReviewService::facts).toList();
            behind.put(change.categoryId(), MonthlyReview.behind(change.differenceCents(), MonthlyReview.payees(payees, month, result.averageMonths())));
        }
        return new Review(month, result, incomeOfMonth, bookedInOtherMonth(incomeOfMonth),
                countsForOtherMonth(month), spent.leftOut(month), budgets.month(month),
                transactions.reviewInboxCount(Scope.PRIVATE, month.atDay(1), month.atEndOfMonth()), basis, soFar, behind);
    }

    static MonthlyReview.CategoryFacts facts(Long id, String name, boolean archived, SpendingService.Spending spent) {
        Map<YearMonth, Long> byMonth = new HashMap<>();
        spent.spent().forEach((month, perCategory) -> {
            Long cents = perCategory.get(id);
            if (cents != null) {
                byMonth.put(month, cents);
            }
        });
        return new MonthlyReview.CategoryFacts(id, name, archived, byMonth);
    }

    /** The month of the earliest booked row of any private account, the account of the private-expenses source included. */
    Optional<YearMonth> historyStart() {
        Map<Long, LocalDate> first = transactions.firstBooked();
        return accounts.everyAccount().stream().filter(account -> account.scope() == Scope.PRIVATE).map(account -> first.get(account.id()))
                .filter(Objects::nonNull).min(Comparator.naturalOrder()).map(YearMonth::from);
    }

    /**
     * Why the months of an average of {@code n} full months before {@code thisMonth} may be incomplete (runway and forecast, issue #505).
     * The stale accounts are shown with their own reasons, so only the other two reasons of {@link MonthlyReview#gaps} are asked for; and the
     * first month of the history is allowed to be partial (history starts on the day of the first row), so an account counts as starting
     * late only when whole months of the average come before its first transaction.
     */
    List<MonthlyReview.Gap> averageGaps(YearMonth thisMonth, int n, Optional<FixedCostBasis> basis) {
        YearMonth first = thisMonth.minusMonths(n);
        LocalDate wholeMonthsFrom = first.plusMonths(1).atDay(1);
        return MonthlyReview.gaps(first, thisMonth.minusMonths(1), accountFacts(basis, Map.of()), accounts.zone()).stream()
                .filter(gap -> gap.why() != MonthlyReview.Why.STARTS_LATE || !gap.firstBooked().orElseThrow().isBefore(wholeMonthsFrom)).toList();
    }

    /** The accounts the figures rest on that have at least one transaction: an account without any would mark every month incomplete. */
    List<MonthlyReview.AccountFacts> accountFacts(Optional<FixedCostBasis> basis, Map<Long, Freshness.Stale> stale) {
        if (basis.isEmpty()) {
            return List.of();
        }
        Map<Long, LocalDate> first = transactions.firstBooked();
        Map<Long, Instant> delivered = transactions.lastDelivered();
        List<MonthlyReview.AccountFacts> facts = new ArrayList<>();
        for (long id : basis.get().accountIds().stream().sorted().toList()) {
            if (transactions.storedCount(id) == 0) {
                continue;
            }
            Account account = accounts.get(id);
            facts.add(new MonthlyReview.AccountFacts(id, account.name(), Optional.ofNullable(stale.get(id)),
                    Optional.ofNullable(delivered.get(id)), Optional.ofNullable(first.get(id))));
        }
        return facts;
    }

    private static List<IncomeMonth.Received> received(IncomeMonth month) {
        List<IncomeMonth.Received> rows = new ArrayList<>();
        month.sources().forEach(source -> rows.addAll(source.rows()));
        rows.addAll(month.other());
        return rows;
    }

    private static final Comparator<IncomeMonth.Received> BY_DATE = Comparator.comparing(IncomeMonth.Received::booked)
            .thenComparingLong(IncomeMonth.Received::transactionId);

    /** The payments that count for the month but were booked in another one. */
    private static List<IncomeMonth.Received> bookedInOtherMonth(IncomeMonth month) {
        return received(month).stream().filter(row -> !YearMonth.from(row.booked()).equals(month.month())).sorted(BY_DATE).toList();
    }

    /** The payments booked in the month that count for the month before or the one after. */
    private List<IncomeMonth.Received> countsForOtherMonth(YearMonth month) {
        List<IncomeMonth.Received> rows = new ArrayList<>();
        for (YearMonth other : List.of(month.minusMonths(1), month.plusMonths(1))) {
            received(income.month(other)).stream().filter(row -> YearMonth.from(row.booked()).equals(month)).forEach(rows::add);
        }
        rows.sort(BY_DATE);
        return rows;
    }
}
