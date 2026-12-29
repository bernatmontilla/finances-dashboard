package finances.assistant;

import static finances.assistant.Answer.amount;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.FixedCostBasis;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.FixedCostSummary;
import finances.accounts.IncomeService;
import finances.accounts.ReservationService;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionService;
import finances.accounts.TransactionTotals;
import finances.categories.Assignment;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.SpendingService;
import finances.categories.Suggestions;
import finances.money.BuildUp;
import finances.money.Freshness;
import finances.money.MonthlyReview;
import finances.money.NetWorth;
import finances.money.Regional;
import finances.sync.FreshnessService;
import finances.sync.HeadlineService;
import finances.sync.MonthlyReviewService;
import finances.sync.NetWorthService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * What the assistant can read (docs/decisions/ai-assistant.md). Every figure is the one a page shows, from the same service; this class picks and names
 * them, and gives each its age (hard rule 9). It writes nothing and logs nothing.
 */
@Component
class AssistantReads {

    /** The most months one answer holds. */
    static final int MAX_MONTHS = 36;
    /** The most payees listed for a month or a category; the rest is counted. */
    static final int MAX_PAYEES = 40;
    private static final int MAX_PAGE = 100_000;
    /** What every spending figure is about; business spending is only in the transactions. */
    private static final String COVERS = "private spending, also when paid from the business; not what the business spent for itself";

    private final AccountService accounts;
    private final TransactionService transactions;
    private final CategoryService categories;
    private final BudgetService budgets;
    private final SpendingService spending;
    private final MonthlyReviewService reviews;
    private final HeadlineService headlines;
    private final NetWorthService netWorth;
    private final FreshnessService freshness;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final ReservationService reservations;
    private final SavingsGoalService goals;
    private final IncomeService income;
    private final AssistantChanges changes;

    AssistantReads(AccountService accounts, TransactionService transactions, CategoryService categories, BudgetService budgets, SpendingService spending,
            MonthlyReviewService reviews, HeadlineService headlines, NetWorthService netWorth, FreshnessService freshness, FixedCostService fixedCosts,
            FixedCostProposalService proposals, ReservationService reservations, SavingsGoalService goals, IncomeService income, AssistantChanges changes) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.categories = categories;
        this.budgets = budgets;
        this.spending = spending;
        this.reviews = reviews;
        this.headlines = headlines;
        this.netWorth = netWorth;
        this.freshness = freshness;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.reservations = reservations;
        this.goals = goals;
        this.income = income;
        this.changes = changes;
    }

    // ----- the age of what is read

    /** How old the bank data under a figure is: when it was last delivered, and every account that is out of date with the reason. */
    private Map<String, Object> data(Optional<FixedCostBasis> basis) {
        return Answer.of("last_delivered", basis.flatMap(FixedCostBasis::oldestDelivery).map(Instant::toString).orElse(null), "out_of_date", outOfDate());
    }

    private List<Map<String, Object>> outOfDate() {
        Map<Long, Freshness.Stale> stale = freshness.staleOfBasis();
        return accounts.everyAccount().stream().filter(account -> !account.archived() && stale.containsKey(account.id()))
                .map(account -> Answer.of("account", account.name(), "why", word(stale.get(account.id()).reason()))).toList();
    }

    private static String word(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static String why(Freshness.Stale stale) {
        return stale == null ? null : word(stale.reason());
    }

    private static List<Map<String, Object>> gaps(List<MonthlyReview.Gap> gaps) {
        return gaps.stream().map(gap -> Answer.of("account", gap.accountName(), "why", word(gap.why()), "last_delivered", gap.delivered().map(Instant::toString).orElse(null),
                "first_transaction", gap.firstBooked().map(LocalDate::toString).orElse(null))).toList();
    }

    // ----- overview

    Map<String, Object> overview(AssistantAccess.Level level) {
        List<AccountSummary> active = accounts.list(false);
        HeadlineService.Headlines now = headlines.headlines();
        MonthlyReviewService.SoFar month = reviews.soFar(freshness.staleOfBasis());
        MonthlyReview.Spending everyday = month.everyday();
        NetWorthService.Glance worth = netWorth.today();
        NetWorth.Figure total = worth.figures().total();
        return Answer.of(
                "today", accounts.today().toString(),
                "currency", Regional.currency(),
                "you_may", level == AssistantAccess.Level.EDIT ? "read and edit" : "read only",
                "accounts", active.stream().map(summary -> account(summary, now.stale().get(summary.account().id()))).toList(),
                "private_free_to_spend", headline(now.privateNumber().result()),
                "business_available", headline(now.business().result()),
                "net_worth", total.known() ? Answer.of("amount", amount(total.cents()), "oldest_part", worth.oldest().map(LocalDate::toString).orElse(null),
                        "out_of_date", worth.anyStale(), "accounts_without_balance", worth.figures().unknown().isEmpty() ? null : worth.figures().unknown())
                        : Answer.of("not_known", word(total.status())),
                "spending_this_month", month.any() ? Answer.of("covers", COVERS,
                        "everyday", amount(everyday.totalCents()), "usual_by_this_day", amount(everyday.totalAverageCents()),
                        "bills", amount(month.bills().spentCents()),
                        "well_above_usual", month.high().stream().map(one -> Answer.of("category_id", one.categoryId(), "category", one.name(),
                                "spent", amount(one.spentCents()), "usual", amount(one.usualCents()))).toList(),
                        "incomplete", gaps(month.gaps())) : null,
                "waiting", Answer.of("transactions_to_categorise", transactions.reviewInboxCount(), "older_transactions_without_category", olderOpen(),
                        "possible_fixed_costs", proposals.proposals().size()),
                "data", data(month.basis()));
    }

    private static Map<String, Object> account(AccountSummary summary, Freshness.Stale stale) {
        Account account = summary.account();
        return Answer.of("account_id", account.id(), "name", account.name(), "scope", account.scope().code(), "kind", word(account.kind()), "source", word(account.source()),
                "balance", summary.latest().map(entry -> amount(entry.amount())).orElse(null),
                "balance_date", summary.latest().map(entry -> entry.date().toString()).orElse(null), "out_of_date", why(stale));
    }

    private Map<String, Object> headline(BuildUp.Result result) {
        if (!result.shown()) {
            return Answer.of("not_known", word(result.hidden()));
        }
        return Answer.of("amount", amount(result.total()), "reserved", amount(result.reserved()),
                "oldest_part", result.oldest() == null || result.oldest().asOf() == null ? null : result.oldest().asOf().atZone(accounts.zone()).toLocalDate().toString(),
                "out_of_date", result.isStale());
    }

    // ----- spending

    Map<String, Object> spendingPerMonth(Arguments given) {
        YearMonth current = reviews.thisMonth();
        YearMonth to = Objects.requireNonNullElse(given.month("to"), current);
        YearMonth from = Objects.requireNonNullElse(given.month("from"), to.minusMonths(11));
        if (to.isAfter(current)) {
            throw new ToolRefused("to is a month that has not begun.");
        }
        if (from.isAfter(to) || !from.plusMonths(MAX_MONTHS).isAfter(to)) {
            throw new ToolRefused("Ask for 1 to " + MAX_MONTHS + " months, from first.");
        }
        SpendingService.Spending found = spending.spending(from, to);
        List<YearMonth> months = new ArrayList<>();
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            months.add(month);
        }
        Map<Long, Category> known = byId();
        Map<Long, Long> perCategory = new HashMap<>();
        Map<String, Object> perMonth = new LinkedHashMap<>();
        for (YearMonth month : months) {
            long inMonth = 0;
            for (Map.Entry<Long, Long> each : found.spent(month).entrySet()) {
                perCategory.merge(each.getKey(), each.getValue(), Math::addExact);
                inMonth = Math.addExact(inMonth, each.getValue());
            }
            perMonth.put(month.toString(), amount(inMonth));
        }
        List<Map<String, Object>> rows = perCategory.entrySet().stream().sorted(Map.Entry.<Long, Long>comparingByValue().reversed()).map(entry -> {
            Map<String, Object> spent = new LinkedHashMap<>();
            months.forEach(month -> {
                long cents = spentOn(entry.getKey(), found.spent(month));
                if (cents != 0) {
                    spent.put(month.toString(), amount(cents));
                }
            });
            return Answer.of("category_id", entry.getKey(), "category", name(known, entry.getKey()), "total", amount(entry.getValue()), "per_month", spent);
        }).toList();
        return Answer.of("from", from.toString(), "to", to.toString(), "running_month", to.equals(current) ? current.toString() : null, "covers", COVERS,
                "accounts_start", starts(),
                "total_per_month", perMonth, "categories", rows, "data", data(budgets.basis()));
    }

    /** From when each private account has transactions: a month before that misses what was paid from it. */
    private List<Map<String, Object>> starts() {
        Map<Long, LocalDate> first = transactions.firstBooked();
        return accounts.everyAccount().stream().filter(account -> account.scope() == Scope.PRIVATE && first.containsKey(account.id()))
                .map(account -> Answer.of("account", account.name(), "first_transaction", first.get(account.id()).toString())).toList();
    }

    /** By hand, because the map of a month without spending refuses the question for a missing category. */
    private static long spentOn(Long category, Map<Long, Long> spent) {
        return spent.entrySet().stream().filter(each -> Objects.equals(each.getKey(), category)).mapToLong(Map.Entry::getValue).sum();
    }

    /** A missing category is payments without one. */
    private static String name(Map<Long, Category> known, Long id) {
        return id == null ? "(no category)" : known.containsKey(id) ? known.get(id).name() : null;
    }

    private Map<Long, Category> byId() {
        return categories.categories().stream().collect(Collectors.toMap(Category::id, category -> category));
    }

    private YearMonth begun(Arguments given) {
        YearMonth current = reviews.thisMonth();
        YearMonth month = Objects.requireNonNullElse(given.month("month"), current);
        if (month.isAfter(current)) {
            throw new ToolRefused("That month has not begun.");
        }
        return month;
    }

    Map<String, Object> month(Arguments given) {
        YearMonth month = begun(given);
        Map<Long, Freshness.Stale> stale = freshness.staleOfBasis();
        MonthlyReviewService.Review review = reviews.review(month, stale);
        MonthlyReview.Result result = review.result();
        MonthlyReviewService.PayeesMonth payees = reviews.payees(month, stale);
        List<Map<String, Object>> lines = new ArrayList<>(result.lines().stream().map(AssistantReads::line).toList());
        if (result.noCategory().spentCents() != 0) {
            lines.add(line(result.noCategory()));
        }
        return Answer.of("month", month.toString(), "running", review.soFar(), "covers", COVERS, "months_in_usual", result.averageMonths(),
                "spent", amount(result.totalSpentCents()), "usual", amount(result.totalAverageCents()),
                "everyday", amount(payees.everyday().totalCents()), "everyday_usual", amount(payees.everyday().totalAverageCents()),
                "bills", amount(payees.bills().spentCents()),
                "income", amount(result.incomeCents()), "saved", amount(result.savingsCents()),
                "saved_percent", result.savingsPercent().isPresent() ? result.savingsPercent().getAsLong() : null,
                "categories", lines, "everyday_payees", payees(payees.payees()), "more_payees", more(payees.payees()),
                "incomplete", gaps(result.gaps()), "data", data(review.basis()));
    }

    private static Map<String, Object> line(MonthlyReview.Line line) {
        return Answer.of("category_id", line.categoryId(), "category", line.categoryId() == null ? "(no category)" : line.name(), "spent", amount(line.spentCents()),
                "usual", amount(line.averageCents()), "difference", amount(line.differenceCents()));
    }

    private static List<Map<String, Object>> payees(List<MonthlyReviewService.PayeeMonth> payees) {
        return payees.stream().limit(MAX_PAYEES).map(payee -> Answer.of("payee", payee.line().name().isEmpty() ? "(no name)" : payee.line().name(),
                "spent", amount(payee.line().spentCents()), "usual", amount(payee.line().averageCents()), "times", payee.often().times(),
                "each", amount(payee.often().eachCents()),
                "usual_times", payee.often().usualTimesTenths().isPresent() ? payee.often().usualTimesTenths().getAsLong() / 10 + "." + payee.often().usualTimesTenths().getAsLong() % 10 : null,
                "is_a_bill", payee.bill() ? true : null)).toList();
    }

    private static Integer more(List<?> payees) {
        return payees.size() > MAX_PAYEES ? payees.size() - MAX_PAYEES : null;
    }

    Map<String, Object> category(Arguments given) {
        Long id = categoryOr(given, "none");
        if (id == null) {
            throw new ToolRefused("category is missing.");
        }
        YearMonth month = begun(given);
        MonthlyReviewService.CategoryMonth found = reviews.category(month, id < 0 ? null : id, freshness.staleOfBasis())
                .orElseThrow(() -> new ToolRefused("There is no category with that id."));
        Map<String, Object> months = new LinkedHashMap<>();
        found.months().months().forEach(each -> each.spentCents().ifPresent(cents -> months.put(each.month().toString(), amount(cents))));
        return Answer.of("category_id", found.categoryId(), "category", found.categoryId() == null ? "(no category)" : found.name(), "covers", COVERS, "month", month.toString(),
                "running", found.soFar(), "spent", amount(found.line().spentCents()), "usual", amount(found.line().averageCents()),
                "bills_in_it", amount(found.bills().spentCents()), "payees", payees(found.payees()), "more_payees", more(found.payees()),
                "whole_months", months, "usual_whole_month", amount(found.months().usualCents()), "incomplete", gaps(found.gaps()), "data", data(found.basis()));
    }

    /** A category as an id, or one of the words, which come back as the ids the transactions filter has for them. */
    private static Long categoryOr(Arguments given, String... words) {
        if (!given.has("category") || !given.given().get("category").isString()) {
            return given.number("category");
        }
        return switch (given.word("category", words)) {
            case "none" -> TransactionFilter.NO_CATEGORY;
            case "transfers" -> TransactionFilter.TRANSFERS;
            default -> TransactionFilter.FILED;
        };
    }

    // ----- transactions

    Map<String, Object> transactions(Arguments given) {
        String direction = given.word("direction", "in", "out");
        TransactionFilter filter = new TransactionFilter(given.text("text"), given.number("account_id"), given.scope("scope"), given.date("from"), given.date("to"),
                direction == null ? null : TransactionFilter.Direction.valueOf(direction.toUpperCase(Locale.ROOT)), given.cents("min_amount"), given.cents("max_amount"),
                categoryOr(given, "none", "transfers", "filed"));
        int page = given.page("page", 1, MAX_PAGE);
        TransactionPage found = transactions.search(filter, page - 1);
        TransactionTotals totals = transactions.totals(filter);
        return Answer.of("found", totals.count(), "not_booked_yet", totals.pendingCount(), "own_transfers", totals.transferCount(), "money_in", amount(totals.incoming()),
                "money_out", amount(totals.outgoing()), "page", page, "more", found.hasNext(), "transactions", rows(found.items()), "data", data(basisOf(filter)));
    }

    /** The age of every account the filter looks at, private and business alike. */
    private Optional<FixedCostBasis> basisOf(TransactionFilter filter) {
        Set<Long> looked = accounts.everyAccount().stream().filter(account -> filter.accountId() == null ? !account.archived() : filter.accountId() == account.id())
                .filter(account -> filter.scope() == null || filter.scope() == account.scope()).map(Account::id).collect(Collectors.toSet());
        return FixedCostBasis.of(looked, transactions.accountsThatDeliver(), transactions.lastDelivered());
    }

    private List<Map<String, Object>> rows(List<Transaction> items) {
        List<Long> ids = items.stream().map(Transaction::id).toList();
        Map<Long, Assignment> assigned = categories.assignments(ids);
        Set<Long> transfers = categories.transfersAmong(ids);
        return items.stream().map(row -> {
            Assignment category = assigned.getOrDefault(row.id(), Assignment.NONE);
            boolean transfer = transfers.contains(row.id());
            return Answer.of("transaction_id", row.id(), "date", row.bookingDate().toString(), "amount", amount(row.amount()), "payee", row.shownCounterparty(),
                    "description", row.shownDescription().isBlank() ? null : row.shownDescription(), "account", row.accountName(),
                    "category_id", transfer ? null : category.categoryId(), "category", transfer ? null : category.categoryName(),
                    "category_from", transfer ? "own_transfer" : switch (category.how()) {
                        case HAND -> "owner";
                        case RULE -> "rule";
                        case FILED -> "filed_by_the_app";
                        case SPLIT -> "split_over_several";
                        case NONE_BY_HAND -> "owner_chose_none";
                        case NONE -> "none";
                    }, "note", row.note(), "not_booked_yet", row.pending() ? true : null);
        }).toList();
    }

    Map<String, Object> toCategorise(Arguments given) {
        int page = given.page("page", 1, MAX_PAGE);
        if ("older".equals(given.word("which", "recent", "older"))) {
            CategoryService.OlderGroups groups = categories.olderGroups(CategoryService.OlderSort.COUNT, page - 1);
            Map<Long, Suggestions.Suggestion> suggested = categories.suggestions(groups.groups().stream().map(CategoryService.OlderGroup::newestId).toList());
            return Answer.of("transactions_left", olderOpen(), "of_them_without_payee", categories.olderWithoutCounterparty(), "page", page, "more", groups.more(),
                    "payees", groups.groups().stream().map(group -> suggestion(Answer.of("transaction_id", group.newestId(), "payee", group.name(), "scope", group.scope().code(),
                            "transactions", group.count(), "sum", amount(group.sumCents()), "first", group.first().toString(), "last", group.last().toString()),
                            suggested.get(group.newestId()))).toList());
        }
        TransactionPage found = transactions.reviewInbox(page - 1);
        Map<Long, Suggestions.Suggestion> suggested = categories.suggestions(found.items().stream().map(Transaction::id).toList());
        return Answer.of("transactions_left", transactions.reviewInboxCount(), "page", page, "more", found.hasNext(),
                "transactions", rows(found.items()).stream().map(row -> suggestion(row, suggested.get((Long) row.get("transaction_id")))).toList());
    }

    /** The older transactions that still wait: neither categorised nor left without a category on purpose. */
    private long olderOpen() {
        CategoryService.OlderProgress progress = categories.olderProgress();
        return progress.total() - progress.categorised() - progress.left();
    }

    private static Map<String, Object> suggestion(Map<String, Object> row, Suggestions.Suggestion suggestion) {
        if (suggestion != null) {
            row.put("suggested_category_id", suggestion.categoryId());
            row.put("suggested_category", suggestion.name());
        }
        return row;
    }

    // ----- categories, plans, changes

    Map<String, Object> categories() {
        Map<Long, Long> used = categories.rowsPerCategory();
        Map<Long, Category> known = byId();
        Map<Long, String> names = accounts.everyAccount().stream().collect(Collectors.toMap(Account::id, Account::name));
        return Answer.of("categories", known.values().stream().sorted(Comparator.comparing(category -> category.name().toLowerCase(Locale.ROOT)))
                        .map(category -> Answer.of("category_id", category.id(), "name", category.name(), "scope", category.forBoth() ? "both" : category.scope().code(),
                                "transactions", used.getOrDefault(category.id(), 0L), "archived", category.archived() ? true : null)).toList(),
                "rules", categories.rules().stream().map(rule -> rule(rule, known, names)).toList());
    }

    private static Map<String, Object> rule(CategoryRule rule, Map<Long, Category> known, Map<Long, String> accountNames) {
        return Answer.of("rule_id", rule.id(), "category_id", rule.categoryId(), "category", name(known, rule.categoryId()), "payee_contains", rule.counterparty(),
                "by_account_number", rule.counterpartyIban() == null ? null : true, "description_words", rule.descriptionWords(),
                "account", rule.accountId() == null ? null : accountNames.get(rule.accountId()), "scope", rule.scope() == null ? null : rule.scope().code(),
                "direction", rule.direction() == null ? null : word(rule.direction()), "bookkeeping_hint", rule.categoryHint());
    }

    Map<String, Object> plans() {
        Map<Long, Category> known = byId();
        BudgetService.BudgetMonth budget = budgets.month(budgets.thisMonth());
        var received = income.month(income.thisMonth());
        Map<String, Object> perScope = new LinkedHashMap<>();
        List<Map<String, Object>> costs = new ArrayList<>();
        List<Map<String, Object>> reserved = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            FixedCostSummary summary = fixedCosts.summary(scope);
            perScope.put(scope.code(), Answer.of("per_month", amount(summary.perMonth()), "per_year", amount(summary.perYear()), "still_to_come_this_month", amount(summary.stillToComeTotal())));
            fixedCosts.months(scope).forEach(month -> costs.add(Answer.of("name", month.cost().name(), "scope", scope.code(), "amount", amount(month.amount()),
                    "every", word(month.cost().rhythm()), "category", month.cost().categoryId() == null ? null : name(known, month.cost().categoryId()),
                    "this_month", word(month.status()), "expected", month.expected().map(LocalDate::toString).orElse(null), "next", month.nextDue().map(LocalDate::toString).orElse(null))));
            reservations.openStandings(scope).forEach(standing -> reserved.add(Answer.of("name", standing.reservation().name(), "scope", scope.code(),
                    "amount", amount(standing.reservation().amount()), "due", standing.reservation().dueDate().toString(), "yearly", standing.reservation().yearly(),
                    "reserved_so_far", amount(standing.reserved()), "per_month", standing.perMonth().map(Answer::amount).orElse(null))));
        }
        return Answer.of("fixed_costs_total", perScope, "fixed_costs", costs,
                "possible_fixed_costs", proposals.proposals().stream().map(one -> Answer.of("name", one.name(), "scope", one.scope().code(), "amount", amount(one.amount()),
                        "every", word(one.rhythm()), "seen_times", one.charges(), "last", one.latestBooked().toString())).toList(),
                "budgets_this_month", budget.rows().stream().map(row -> Answer.of("category_id", row.category().id(), "category", row.category().name(),
                        "limit", amount(row.limitCents()), "spent", amount(row.spentCents()), "bills_still_to_come", amount(row.committedCents()),
                        "left", amount(row.progress().leftCents()))).toList(),
                "reserved", reserved,
                "savings_goals", goals.everyAccountWithGoals().stream().flatMap(account -> account.open().stream().map(goal -> Answer.of("name", goal.goal().name(),
                        "account", account.account().name(), "target", amount(goal.goal().target()), "by", goal.goal().targetDate() == null ? null : goal.goal().targetDate().toString(),
                        "saved", amount(goal.progress()), "balance_date", goal.balanceDate() == null ? null : goal.balanceDate().toString(), "needed_per_month", amount(goal.monthly()),
                        "reached_at_this_pace", goal.pace() == null || goal.pace().reached() == null ? null : goal.pace().reached().toString()))).toList(),
                "income_this_month", received.sources().stream().map(source -> Answer.of("name", source.source().name(), "expected", source.expected().map(Answer::amount).orElse(null),
                        "received", amount(source.received()))).toList(),
                "other_income_this_month", amount(received.otherTotal()),
                "data", data(budget.basis()));
    }

    Map<String, Object> changes(Arguments given) {
        return Answer.of("changes", changes.newest(given.page("limit", 20, 200)).stream().map(change -> Answer.of("change_id", change.id(), "at", change.at().toString(),
                "what", change.tool(), "detail", AssistantEdits.shown(AssistantTools.plain(change.detail())), "put_back", change.undone())).toList());
    }
}
