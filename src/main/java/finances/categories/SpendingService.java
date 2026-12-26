package finances.categories;

import finances.accounts.IncomeService;
import finances.accounts.TransactionService;
import finances.data.VisitMemory;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The one calculation of "spent per category per month" (issue #120, {@code docs/decisions/120-monthly-review.md}): the budgets page, the
 * monthly review and whatever sums spending later all read it, so one category never has two figures. Read only and worked out when read,
 * from booked transactions; nothing is stored, so a sync, an import, a restore or a migration has nothing to lose (hard rule 10). Nothing
 * here logs (hard rule 11).
 *
 * <p>Counted are the booked rows of the private-scope accounts (archived ones and the account of the private-expenses source included)
 * that are not transfers and that their source still reports, booked within the month. A split row counts each part in its own category
 * with the part's signed amount; any other row counts in the category the owner chose, else the one a rule gave it, and a row with neither
 * counts in "no category" (the key {@code null}). Spent is minus the sum of the signed amounts, so a refund lowers it and a figure below
 * zero is shown as it is.
 *
 * <p>A part of a split without a category (issue #258) counts in "no category" (the key {@code null}), as a row marked "no category" does.
 *
 * <p>An advanced part of a split (issue #156) is in a table of its own, so it is in no category and no figure here; a row that is linked as the
 * repayment of an advance is left out too: it is neither a refund in a category nor in "no category". A row linked for only a part of its amount
 * (issue #518) counts for the rest, as it would without the link.
 *
 * <p>Rule 1 (lead, issue #120): an incoming row counts exactly once. A row that is income (counted for an income source, or "other income":
 * counted for none, with no split and no category, see {@link IncomeService#countedAsIncome}) is left out here; any other incoming row is a
 * refund and lowers its category.
 */
@Service
public class SpendingService {

    private final JdbcClient jdbc;
    private final IncomeService income;

    public SpendingService(JdbcClient jdbc, IncomeService income) {
        this.jdbc = jdbc;
        this.income = income;
    }

    /**
     * An incoming row that rule 1 left out of the spending of a category: income, not spending. {@code categoryId} is null for "no
     * category"; {@code cents} is its signed amount (above zero), for a split row the part's.
     */
    public record LeftOut(long transactionId, LocalDate booked, String counterparty, Long categoryId, long cents) {
    }

    /**
     * Spent per month and category from one range of months. {@code spent} has a month only when it has a row; its inner map has the
     * category id as key ({@code null} for no category) and what was spent in cents.
     */
    public record Spending(Map<YearMonth, Map<Long, Long>> spent, List<LeftOut> leftOut) {

        /** What was spent in the month per category; empty when nothing was. */
        public Map<Long, Long> spent(YearMonth month) {
            return spent.getOrDefault(month, Map.of());
        }

        /** The rows left out of the month's spending because they are income. */
        public List<LeftOut> leftOut(YearMonth month) {
            return leftOut.stream().filter(row -> YearMonth.from(row.booked()).equals(month)).toList();
        }
    }

    /**
     * One counted payment, or one part of a split one: {@code cents} is its signed amount, {@code categoryId} null for "no category".
     * {@code toAccount}: the counterparty has a bank account number, as in a transfer or a direct debit, so its name can be a person's; a card payment has none.
     * {@code accountId} is the owner's account it was paid from.
     */
    public record Payment(long transactionId, LocalDate booked, String counterparty, String description, Long categoryId, long cents, boolean toAccount,
            long accountId) {
    }

    /** The payments of one counterparty: {@code name} is the newest spelling, empty when the payments name none; the newest payment first. */
    public record Payee(String name, List<Payment> payments) {
    }

    /** Every payment that counts as spending in a range of months, one by one, and the rows left out because they are income. */
    public record Payments(List<Payment> counted, List<LeftOut> leftOut) {

        /** The same payments added up per month and category: the figures of {@link SpendingService#spending(YearMonth, YearMonth)}. */
        public Spending spending() {
            Map<YearMonth, Map<Long, Long>> sums = new HashMap<>();
            counted.forEach(payment -> add(sums, payment.booked(), payment.categoryId(), payment.cents()));
            return new Spending(negated(sums), leftOut);
        }

        /** The same up to a day of the month in every month before {@code last}, as {@link SpendingService#payments} counts them. */
        public Payments through(YearMonth last, int throughDay) {
            return new Payments(counted.stream().filter(payment -> counts(payment.booked(), last, throughDay)).toList(), leftOut);
        }

        /** Without the payments of these transactions; a split one is left out with all its parts. */
        public Payments without(Set<Long> transactionIds) {
            return new Payments(counted.stream().filter(payment -> !transactionIds.contains(payment.transactionId())).toList(), leftOut);
        }

        /** The payments of one category ({@code null}: no category) per counterparty; names that differ only in case or spaces are one. */
        public List<Payee> payees(Long categoryId) {
            return payees(payment -> Objects.equals(payment.categoryId(), categoryId));
        }

        /** The payments of every category per counterparty. */
        public List<Payee> payees() {
            return payees(payment -> true);
        }

        /** The payments of one counterparty in every category; empty when there are none. */
        public Optional<Payee> payee(String counterparty) {
            String wanted = RuleMatcher.fold(counterparty);
            return payees(payment -> RuleMatcher.fold(payment.counterparty()).equals(wanted)).stream().findFirst();
        }

        private List<Payee> payees(Predicate<Payment> which) {
            Map<String, List<Payment>> groups = new LinkedHashMap<>();
            counted.stream().filter(which)
                    .sorted(Comparator.comparing(Payment::booked).thenComparingLong(Payment::transactionId).reversed())
                    .forEach(payment -> groups.computeIfAbsent(RuleMatcher.fold(payment.counterparty()), key -> new ArrayList<>()).add(payment));
            return groups.values().stream().map(payments -> new Payee(payments.getFirst().counterparty() == null ? ""
                    : payments.getFirst().counterparty().strip(), List.copyOf(payments))).toList();
        }
    }

    /**
     * What is left of a written-off advance (issue #517, alias {@code sa}): its size minus the repayments whose incoming row still counts (booked,
     * not a transfer, still reported), never below 0. The same rule as the open rest in {@link AdvanceService}, worked out when read, never stored.
     */
    private static final String WRITTEN_OFF_REST = "max(0, -sa.amount_cents - coalesce((select sum(s.amount_cents) from advance_settlement s"
            + " join transactions r on r.id = s.transaction_id where s.advance_id = sa.id and r.status = 'booked' and r.is_transfer = 0"
            + " and r.no_longer_reported_at is null), 0))";

    /** What was spent in a month, in cents, per category ({@code null}: no category). */
    public Map<Long, Long> spent(YearMonth month) {
        return spending(month, month).spent(month);
    }

    /**
     * What was spent in every month from {@code from} to {@code to} (both included), in one streamed query: one row at a time is read and
     * added with {@link Math#addExact}, so a long range holds no more than its sums in memory. Every value is bound.
     */
    public Spending spending(YearMonth from, YearMonth to) {
        return spending(from, to, Set.of());
    }

    public Spending spending(YearMonth from, YearMonth to, Set<Long> leaveOut) {
        return spending(from, to, leaveOut, null);
    }

    /**
     * The same, without the rows whose transaction id is in {@code leaveOut}: a split row is left out with all its parts (issue #207: the
     * forecast leaves out what a fixed cost already covers). With {@code onlyAccounts} (not null), only the rows of those accounts count:
     * the forecast starts from the accounts of Private free to spend, so spending paid from any other account (the business-paid
     * bookkeeping account, savings, a loan) does not lower it. The sets are only read; nothing is stored.
     */
    public Spending spending(YearMonth from, YearMonth to, Set<Long> leaveOut, Set<Long> onlyAccounts) {
        Map<YearMonth, Map<Long, Long>> sums = new HashMap<>();
        List<LeftOut> leftOut = new ArrayList<>();
        read(from, to, leaveOut, onlyAccounts, payment -> add(sums, payment.booked(), payment.categoryId(), payment.cents()), leftOut::add);
        return new Spending(negated(sums), List.copyOf(leftOut));
    }

    /**
     * The payments behind {@link #spending(YearMonth, YearMonth)}, one by one, up to a day of the month: the months before {@code to} count only what was
     * booked up to and including day {@code throughDay} (31 is the whole month), so the running month {@code to} can be compared with the same part of
     * the months before it.
     */
    public Payments payments(YearMonth from, YearMonth to, int throughDay) {
        List<Payment> counted = new ArrayList<>();
        List<LeftOut> leftOut = new ArrayList<>();
        read(from, to, Set.of(), null, payment -> {
            if (counts(payment.booked(), to, throughDay)) {
                counted.add(payment);
            }
        }, leftOut::add);
        return new Payments(List.copyOf(counted), List.copyOf(leftOut));
    }

    private static boolean counts(LocalDate booked, YearMonth last, int throughDay) {
        return booked.getDayOfMonth() <= throughDay || YearMonth.from(booked).equals(last);
    }

    private static void add(Map<YearMonth, Map<Long, Long>> sums, LocalDate booked, Long category, long cents) {
        sums.computeIfAbsent(YearMonth.from(booked), month -> new HashMap<>()).merge(category, cents, Math::addExact);
    }

    /** Spent is minus the sum of the signed amounts. */
    private static Map<YearMonth, Map<Long, Long>> negated(Map<YearMonth, Map<Long, Long>> sums) {
        Map<YearMonth, Map<Long, Long>> spent = new HashMap<>();
        sums.forEach((month, perCategory) -> {
            Map<Long, Long> negated = new HashMap<>();
            perCategory.forEach((category, sum) -> negated.put(category, Math.negateExact(sum)));
            spent.put(month, negated);
        });
        return spent;
    }

    /** A row of {@link #read}, before anything is left out: {@code income} is what rule 1 says. */
    private record Row(Payment payment, boolean income) {
    }

    /**
     * Each row goes to {@code asSpending}, or to {@code asIncome} when rule 1 leaves it out. While a page is made its rows are kept, because
     * several parts of a page add up the same months (two years or so); any other caller gets them streamed.
     */
    private void read(YearMonth from, YearMonth to, Set<Long> leaveOut, Set<Long> onlyAccounts, Consumer<Payment> asSpending,
            Consumer<LeftOut> asIncome) {
        Consumer<Row> use = row -> {
            Payment payment = row.payment();
            if (leaveOut.contains(payment.transactionId()) || onlyAccounts != null && !onlyAccounts.contains(payment.accountId())) {
                return;
            }
            if (row.income()) {
                asIncome.accept(new LeftOut(payment.transactionId(), payment.booked(), payment.counterparty(), payment.categoryId(), payment.cents()));
            } else {
                asSpending.accept(payment);
            }
        };
        if (!VisitMemory.isOn()) {
            read(from, to, use);
            return;
        }
        // By month: what a page asks for overlaps (this month, the year up to it, the two years before it), and a month is read once.
        Map<YearMonth, List<Row>> known = VisitMemory.once(HashMap::new, this, "months");
        List<List<Row>> months = new ArrayList<>();
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            YearMonth first = month;
            if (!known.containsKey(first)) {
                YearMonth last = first;
                while (last.isBefore(to) && !known.containsKey(last.plusMonths(1))) {
                    last = last.plusMonths(1);
                }
                Map<YearMonth, List<Row>> found = new HashMap<>();
                read(first, last, row -> found.computeIfAbsent(YearMonth.from(row.payment().booked()), key -> new ArrayList<>()).add(row));
                for (YearMonth read = first; !read.isAfter(last); read = read.plusMonths(1)) {
                    known.put(read, found.getOrDefault(read, List.of()));
                }
            }
            months.add(known.get(first));
        }
        months.reversed().forEach(rows -> rows.forEach(use)); // the newest first, about as they come without the memory; no caller counts on an order
    }

    /** The one query of every method here. */
    private void read(YearMonth from, YearMonth to, Consumer<Row> use) {
        String first = from.atDay(1).toString();
        String last = to.atEndOfMonth().toString();
        Set<Long> incomeRows = new HashSet<>(income.countedAsIncome(from.atDay(1), to.atEndOfMonth()));
        String counted = " a.scope = 'private' and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null"
                + " and t.booking_date >= ? and t.booking_date <= ?";
        String columns = "t.id as id, a.id as account_id, t.booking_date as booking_date, case when t.clean_description is not null then t.clean_counterparty"
                + " else t.counterparty_name end as counterparty, case when t.clean_description is not null then t.clean_description else t.description end as description,"
                + " coalesce(t.clean_counterparty_iban, '') || coalesce(t.counterparty_iban, '') <> '' as to_account";
        String sql = "select id, account_id, booking_date, counterparty, description, to_account, category_id, cents from ("
                + " select " + columns + ", p.category_id as category_id, p.amount_cents as cents from transaction_split_part p"
                + " join transactions t on t.id = p.transaction_id join account a on a.id = t.account_id where" + counted
                + " union all"
                + " select " + columns + ", null as category_id, n.amount_cents as cents from split_no_category_part n"
                + " join transactions t on t.id = n.transaction_id join account a on a.id = t.account_id where" + counted
                + " union all"
                + " select " + columns + ", coalesce(h.category_id, t.rule_category_id) as category_id,"
                // A row linked as the repayment of advances counts for what is left of it (issue #518): nothing when the links take all of it.
                + " t.amount_cents - " + TransactionService.PAID_BACK_CENTS + " as cents"
                + " from transactions t join account a on a.id = t.account_id left join transaction_category h on h.transaction_id = t.id"
                + " where" + counted + " and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)"
                + " and (t.amount_cents <= 0 or t.amount_cents > " + TransactionService.PAID_BACK_CENTS + ")"
                // What is still open of a written-off advance (issue #517) is the owner's spending, in the category chosen, in the booking month of the advance.
                + " union all"
                + " select " + columns + ", w.category_id as category_id, -" + WRITTEN_OFF_REST + " as cents from split_advance sa"
                + " join advance_writeoff w on w.advance_id = sa.id join transactions t on t.id = sa.transaction_id join account a on a.id = t.account_id"
                + " where" + counted + " and " + WRITTEN_OFF_REST + " > 0"
                + ")";
        jdbc.sql(sql).params(first, last, first, last, first, last, first, last).query(rs -> {
            long id = rs.getLong("id");
            LocalDate booked = LocalDate.parse(rs.getString("booking_date"));
            Long category = rs.getObject("category_id") == null ? null : rs.getLong("category_id");
            use.accept(new Row(new Payment(id, booked, rs.getString("counterparty"), rs.getString("description"), category, rs.getLong("cents"),
                    rs.getBoolean("to_account"), rs.getLong("account_id")), incomeRows.contains(id)));
        });
    }
}
