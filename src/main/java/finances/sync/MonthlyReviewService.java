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
import finances.money.SpendingSignals;
import finances.money.SuggestedLimits;
import finances.settings.AutomationSettings;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final Bills bills;
    private AutomationSettings settings;

    MonthlyReviewService(IncomeService income, SpendingService spending, BudgetService budgets, TransactionService transactions,
            AccountService accounts, CategoryService categories, Bills bills) {
        this.income = income;
        this.spending = spending;
        this.budgets = budgets;
        this.transactions = transactions;
        this.accounts = accounts;
        this.categories = categories;
        this.bills = bills;
    }

    /** Set by Spring; without it a category runs high as it does when the owner chose nothing. */
    @Autowired(required = false)
    void setSettings(AutomationSettings settings) {
        this.settings = settings;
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

    /**
     * The spending of the running month, compared with the same part of the months before; {@code any} is false without a single booked row.
     * {@code spending} is all of it, {@code everyday} the same without the bills ({@link Bills}) and {@code bills} what those add up to.
     * {@code high} are the categories whose everyday spending runs well above their usual, and {@code week} the seven days up to yesterday.
     */
    public record SoFar(YearMonth month, MonthlyReview.Spending spending, MonthlyReview.Spending everyday, MonthlyReview.PayeeLine bills, boolean any,
            List<SpendingSignals.High> high, SpendingSignals.Week week, Optional<FixedCostBasis> basis, List<MonthlyReview.Gap> gaps) {

        /** Whether there are bills in this month or in the usual one: without any, everyday spending is all spending. */
        public boolean hasBills() {
            return bills.any();
        }
    }

    /**
     * One category of one month, down to its payments. {@code categoryId} is null for "no category". {@code payees} are the counterparties
     * with a payment in the month, the largest first; {@code behind} the ones that made the difference, a missing one included.
     * {@code bills} is how much of the month and of its usual is bills, {@code months} the whole months up to this one.
     */
    public record CategoryMonth(YearMonth month, Long categoryId, String name, boolean archived, int averageMonths, MonthlyReview.Line line,
            MonthlyReview.PayeeLine bills, MonthlyReview.Months months, List<PayeeMonth> payees, List<MonthlyReview.PayeeLine> behind, List<SpendingService.LeftOut> leftOut, Optional<FixedCostBasis> basis,
            boolean soFar, List<MonthlyReview.Gap> gaps) {
    }

    /** A counterparty with its payments of the month, the newest first; {@code bill} when every one of them is a bill. */
    public record PayeeMonth(MonthlyReview.PayeeLine line, MonthlyReview.Often often, boolean bill, List<SpendingService.Payment> payments) {
    }

    /**
     * The counterparties of the everyday spending of one month over all categories, the largest first. {@code everyday} has the total against the usual
     * and {@code bills} what the bills left out of it add up to.
     */
    public record PayeesMonth(YearMonth month, MonthlyReview.Spending everyday, MonthlyReview.PayeeLine bills, List<PayeeMonth> payees,
            Optional<FixedCostBasis> basis, boolean soFar, List<MonthlyReview.Gap> gaps) {
    }

    /** One counterparty over all categories and with its bills, in one month and in the months up to it; {@code categories} are the names by id. */
    public record OnePayee(YearMonth month, PayeeMonth payee, MonthlyReview.PayeeLine bills, int averageMonths, MonthlyReview.Months months, Map<Long, String> categories,
            Optional<FixedCostBasis> basis, boolean soFar, List<MonthlyReview.Gap> gaps) {
    }

    /** What was spent so far in the running month (Today); {@code stale} as in {@link #review}. */
    public SoFar soFar(Map<Long, Freshness.Stale> stale) {
        YearMonth month = thisMonth();
        Optional<YearMonth> start = historyStart();
        SpendingService.Payments whole = wholeMonths(month);
        SpendingService.Payments payments = through(month, whole);
        Set<Long> billIds = billsUpTo(month);
        MonthlyReview.Spending everyday = compared(month, start, payments.without(billIds));
        Reach reach = reach(whole.without(billIds), stale);
        return new SoFar(month, compared(month, start, payments), everyday, billsLine(month, start, payments.counted(), billIds), start.isPresent(),
                high(month, reach, whole.without(billIds)), week(accounts.today().minusDays(1), whole, billIds, reach), budgets.basis(),
                gaps(month, budgets.basis(), stale));
    }

    /** A week of everyday spending, with the name of the category furthest above its usual week (empty when none is). */
    public record NamedWeek(SpendingSignals.Week week, Optional<String> category) {
    }

    /** The everyday spending of the seven days up to and including {@code to}, against the weeks before (docs/decisions/spending-messages.md); {@code stale} as in {@link #review}. */
    public NamedWeek week(LocalDate to, Map<Long, Freshness.Stale> stale) {
        YearMonth month = YearMonth.from(to);
        SpendingService.Payments whole = wholeMonths(month);
        Set<Long> billIds = billsUpTo(month);
        SpendingSignals.Week week = week(to, whole, billIds, reach(whole.without(billIds), stale));
        return new NamedWeek(week, week.above().flatMap(above -> categories.categories().stream().filter(category -> category.id() == above.categoryId()).findFirst())
                .map(Category::name));
    }

    /** The categories whose everyday spending runs well above their usual in the running month, the furthest above first. */
    public List<SpendingSignals.High> high() {
        YearMonth month = thisMonth();
        SpendingService.Payments everyday = wholeMonths(month).without(billsUpTo(month));
        return high(month, reach(everyday, Map.of()), everyday);
    }

    /**
     * The days for which all the accounts that are paid from have data: from the first booked payment of the account that starts last, up to the last whole
     * day before the delivery of the one that was delivered longest ago. {@code until} is empty when one of them is stale or was never delivered. An archived
     * account has nothing to come, so it does not count for {@code until}.
     */
    private record Reach(Optional<LocalDate> from, Optional<LocalDate> until) {
    }

    /** An account that starts late would make the usual too low, and one that was not delivered lately the last days: see {@link Reach}. */
    private Reach reach(SpendingService.Payments everyday, Map<Long, Freshness.Stale> stale) {
        Set<Long> paidFrom = everyday.counted().stream().map(SpendingService.Payment::accountId).collect(Collectors.toSet());
        List<Account> used = accounts.everyAccount().stream().filter(account -> paidFrom.contains(account.id())).toList();
        List<Long> open = used.stream().filter(account -> !account.archived()).map(Account::id).toList();
        Map<Long, LocalDate> first = transactions.firstBooked();
        Map<Long, Instant> delivered = transactions.lastDelivered();
        // The private-expenses source always delivers from January of last year on, so its first expense is the first there was.
        Optional<LocalDate> from = used.stream().filter(account -> account.source() != Source.BOOKKEEPING).map(account -> first.get(account.id()))
                .filter(Objects::nonNull).max(Comparator.naturalOrder()).or(this::firstBooked);
        boolean known = open.stream().allMatch(id -> !stale.containsKey(id) && delivered.containsKey(id));
        return new Reach(from, known ? open.stream().map(id -> delivered.get(id).atZone(accounts.zone()).toLocalDate().minusDays(1)).min(Comparator.naturalOrder())
                : Optional.empty());
    }

    /** A counterparty with a bank account number can be a person, and a person's name never leaves in a message (hard rule 7): it counts without its name. */
    private static SpendingSignals.Week week(LocalDate to, SpendingService.Payments whole, Set<Long> billIds, Reach reach) {
        Set<Long> unnamed = whole.payees().stream().filter(payee -> payee.payments().stream().anyMatch(SpendingService.Payment::toAccount))
                .flatMap(payee -> payee.payments().stream()).map(SpendingService.Payment::transactionId).collect(Collectors.toSet());
        return SpendingSignals.week(to, reach.from(), whole.without(billIds).payees().stream().flatMap(payee -> payee.payments().stream()
                .map(payment -> new SpendingSignals.Spent(payment.booked(), payment.categoryId(), unnamed.contains(payment.transactionId()) ? "" : payee.name(),
                        Math.negateExact(payment.cents())))).toList(), reach.until().filter(day -> !day.isBefore(to)).isPresent());
    }

    /** {@code whole} is the everyday spending of whole months; only the months for which every account has data count as usual. */
    private List<SpendingSignals.High> high(YearMonth month, Reach reach, SpendingService.Payments whole) {
        Optional<YearMonth> start = reach.from().map(YearMonth::from);
        Map<Long, Set<Long>> paid = new HashMap<>();
        for (SpendingService.Payment payment : through(month, whole).counted()) {
            if (payment.categoryId() != null && payment.cents() < 0 && YearMonth.from(payment.booked()).equals(month)) {
                paid.computeIfAbsent(payment.categoryId(), id -> new HashSet<>()).add(payment.transactionId());
            }
        }
        Map<YearMonth, Map<Long, Long>> perMonth = whole.spending().spent();
        Map<Long, SpendingSignals.Use> use = new HashMap<>();
        paid.forEach((category, transactionIds) -> use.put(category, new SpendingSignals.Use(transactionIds.size(), (int) perMonth.entrySet().stream()
                .filter(of -> of.getKey().isBefore(month) && !of.getKey().isBefore(start.orElse(month)) && of.getValue().getOrDefault(category, 0L) > 0).count())));
        Map<Long, Long> usualMonth = new HashMap<>();
        compared(month, start, whole).lines().forEach(line -> usualMonth.put(line.categoryId(), line.averageCents().orElse(0)));
        return SpendingSignals.high(compared(month, start, through(month, whole)), usualMonth, use, settings == null ? SpendingSignals.Sensitivity.NORMAL : settings.spendingWarning());
    }

    /** A monthly limit suggested for every category that can get a budget now, from the same usual month as the review (docs/decisions/goals-and-budgets-little-upkeep.md). */
    public SuggestedLimits.Result suggestedLimits() {
        YearMonth month = thisMonth();
        SpendingService.Payments whole = wholeMonths(month);
        SpendingService.Spending all = whole.spending();
        SpendingService.Spending everyday = whole.without(billsUpTo(month)).spending();
        return SuggestedLimits.of(month, MonthlyReview.averageMonths(month, historyStart()), budgets.month(month).available().stream().map(category -> {
            Map<YearMonth, Long> spent = facts(category.id(), category.name(), false, all).spentByMonth();
            Map<YearMonth, Long> withoutBills = facts(category.id(), category.name(), false, everyday).spentByMonth();
            Map<YearMonth, Long> bills = new HashMap<>();
            spent.forEach((of, cents) -> bills.put(of, Math.subtractExact(cents, withoutBills.getOrDefault(of, 0L))));
            return new SuggestedLimits.Facts(category.id(), category.name(), spent, bills);
        }).toList());
    }

    /** Why the months {@link #suggestedLimits} rests on may be incomplete: a usual month that is too low suggests a limit that is too low. */
    public List<MonthlyReview.Gap> suggestedLimitsGaps(int months) {
        return months == 0 ? List.of() : averageGaps(thisMonth(), months, budgets.basis());
    }

    /** The everyday spending of a month up to the current one per counterparty, whatever its category. */
    public PayeesMonth payees(YearMonth month, Map<Long, Freshness.Stale> stale) {
        Optional<YearMonth> start = historyStart();
        SpendingService.Payments payments = payments(month);
        Set<Long> billIds = billsUpTo(month);
        SpendingService.Payments everyday = payments.without(billIds);
        MonthlyReview.Spending spent = compared(month, start, everyday);
        return new PayeesMonth(month, spent, billsLine(month, start, payments.counted(), billIds),
                largestFirst(everyday.payees().stream().map(payee -> payeeMonth(payee, month, spent.averageMonths(), billIds))
                        .filter(payee -> !payee.payments().isEmpty()).toList()),
                budgets.basis(), month.equals(thisMonth()), gaps(month, budgets.basis(), stale));
    }

    /** One counterparty in a month up to the current one, by the name its payments show. */
    public OnePayee payee(YearMonth month, String counterparty, Map<Long, Freshness.Stale> stale) {
        Optional<YearMonth> start = historyStart();
        int averageMonths = MonthlyReview.averageMonths(month, start);
        SpendingService.Payments whole = wholeMonths(month);
        SpendingService.Payee all = whole.payee(counterparty).orElseGet(() -> new SpendingService.Payee(counterparty.strip(), List.of()));
        SpendingService.Payee compared = through(month, whole).payee(counterparty).orElseGet(() -> new SpendingService.Payee(all.name(), List.of()));
        Map<Long, String> names = new HashMap<>();
        categories.categories().forEach(category -> names.put(category.id(), category.name()));
        Set<Long> billIds = billsUpTo(month);
        return new OnePayee(month, payeeMonth(compared, month, averageMonths, billIds), billsLine(month, start, compared.payments(), billIds), averageMonths,
                MonthlyReview.months(month, start, facts(all).spentByMonth()), names, budgets.basis(), month.equals(thisMonth()),
                gaps(month, budgets.basis(), stale));
    }

    /** One category of a month up to the current one with its counterparties and payments; empty when there is no such category. */
    public Optional<CategoryMonth> category(YearMonth month, Long categoryId, Map<Long, Freshness.Stale> stale) {
        Optional<Category> category = categoryId == null ? Optional.empty()
                : categories.categories().stream().filter(c -> c.id() == categoryId).findFirst();
        if (categoryId != null && category.isEmpty()) {
            return Optional.empty();
        }
        SpendingService.Payments whole = wholeMonths(month);
        SpendingService.Payments payments = through(month, whole);
        Set<Long> billIds = billsUpTo(month);
        Optional<YearMonth> start = historyStart();
        String name = category.map(Category::name).orElse("");
        boolean archived = category.map(Category::archived).orElse(false);
        MonthlyReview.Spending spent = MonthlyReview.spending(month, start, List.of(),
                facts(categoryId, name, archived, payments.spending()));
        MonthlyReview.Line line = spent.noCategory();
        List<PayeeMonth> payees = new ArrayList<>();
        List<MonthlyReview.PayeeLine> all = new ArrayList<>();
        for (SpendingService.Payee payee : payments.payees(categoryId)) {
            PayeeMonth compared = payeeMonth(payee, month, spent.averageMonths(), billIds);
            all.add(compared.line());
            if (!compared.payments().isEmpty()) {
                payees.add(compared);
            }
        }
        List<SpendingService.Payment> ofCategory = payments.counted().stream().filter(payment -> Objects.equals(payment.categoryId(), categoryId)).toList();
        return Optional.of(new CategoryMonth(month, categoryId, name, archived, spent.averageMonths(), line, billsLine(month, start, ofCategory, billIds),
                MonthlyReview.months(month, start, facts(categoryId, name, archived, whole.spending()).spentByMonth()), largestFirst(payees),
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

    /** The payments of the month and of the part of the months before it that it is compared with. */
    private SpendingService.Payments payments(YearMonth month) {
        return through(month, wholeMonths(month));
    }

    private SpendingService.Payments wholeMonths(YearMonth month) {
        return spending.payments(month.minusMonths(MonthlyReview.AVERAGE_MONTHS), month, MonthlyReview.WHOLE_MONTH);
    }

    private SpendingService.Payments through(YearMonth month, SpendingService.Payments whole) {
        return whole.through(month, MonthlyReview.comparedThrough(month, accounts.today()));
    }

    private Set<Long> billsUpTo(YearMonth month) {
        return bills.between(month.minusMonths(MonthlyReview.AVERAGE_MONTHS), month);
    }

    private MonthlyReview.Spending compared(YearMonth month, Optional<YearMonth> start, SpendingService.Payments payments) {
        SpendingService.Spending spent = payments.spending();
        return MonthlyReview.spending(month, start, categoryFacts(spent), facts(null, "", false, spent));
    }

    /** What the bills among some payments add up to in the month against the usual, as one line without a name. */
    private static MonthlyReview.PayeeLine billsLine(YearMonth month, Optional<YearMonth> start, List<SpendingService.Payment> payments, Set<Long> billIds) {
        MonthlyReview.PayeeFacts paid = facts(new SpendingService.Payee("", payments.stream().filter(payment -> billIds.contains(payment.transactionId())).toList()));
        return MonthlyReview.payees(List.of(paid), month, MonthlyReview.averageMonths(month, start)).getFirst();
    }

    private static List<PayeeMonth> largestFirst(List<PayeeMonth> payees) {
        return payees.stream().sorted(Comparator.comparingLong((PayeeMonth payee) -> payee.line().spentCents()).reversed()
                .thenComparing(payee -> payee.line().name())).toList();
    }

    private static PayeeMonth payeeMonth(SpendingService.Payee payee, YearMonth month, int averageMonths, Set<Long> billIds) {
        List<SpendingService.Payment> inMonth = payee.payments().stream().filter(payment -> YearMonth.from(payment.booked()).equals(month)).toList();
        return new PayeeMonth(MonthlyReview.payees(List.of(facts(payee)), month, averageMonths).getFirst(),
                MonthlyReview.often(paid(payee), month, averageMonths),
                !inMonth.isEmpty() && inMonth.stream().allMatch(payment -> billIds.contains(payment.transactionId())), inMonth);
    }

    /** How many times a counterparty was paid per month and how much: the parts of a split payment are one time, and money back is none. */
    private static Map<YearMonth, MonthlyReview.Paid> paid(SpendingService.Payee payee) {
        Map<Long, Long> perTransaction = new HashMap<>();
        Map<Long, YearMonth> monthOf = new HashMap<>();
        payee.payments().forEach(payment -> {
            perTransaction.merge(payment.transactionId(), Math.negateExact(payment.cents()), Math::addExact);
            monthOf.put(payment.transactionId(), YearMonth.from(payment.booked()));
        });
        Map<YearMonth, MonthlyReview.Paid> paid = new HashMap<>();
        perTransaction.forEach((id, cents) -> {
            if (cents > 0) {
                paid.merge(monthOf.get(id), new MonthlyReview.Paid(1, cents),
                        (a, b) -> new MonthlyReview.Paid(Math.addExact(a.times(), b.times()), Math.addExact(a.cents(), b.cents())));
            }
        });
        return paid;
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
        return firstBooked().map(YearMonth::from);
    }

    /** The day of the earliest booked row of any private account, the account of the private-expenses source included. */
    private Optional<LocalDate> firstBooked() {
        Map<Long, LocalDate> first = transactions.firstBooked();
        return accounts.everyAccount().stream().filter(account -> account.scope() == Scope.PRIVATE).map(account -> first.get(account.id()))
                .filter(Objects::nonNull).min(Comparator.naturalOrder());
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
