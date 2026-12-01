package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.money.NetWorth;
import finances.sync.NetWorthService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What the wealth page shows (issue #265): the figures come from {@code NetWorth} through {@code NetWorthService}; this class only formats
 * them and picks message keys. It adds no amounts, and nothing here logs.
 */
final class WealthViews {

    private WealthViews() {
    }

    /**
     * One figure: the amount as text, or the message key of why there is none. {@code negative} is a net worth below zero; {@code owed}
     * shows the amount as an amount owed (the debt part).
     */
    record Figure(String amount, String hiddenKey, boolean negative, boolean owed) {

        public boolean shown() {
            return amount != null;
        }
    }

    /** A part of net worth with the label of its kind or scope. */
    record Part(String labelKey, Figure figure) {
    }

    /** A counted account: its newest balance with its age (null while it has none), why it is stale and whether it is a business current account. */
    record Row(long id, String name, AccountViews.BalanceView balance, AccountViews.StaleView stale, boolean debt, boolean businessCurrent) {
    }

    /** The accounts of one kind, under its label. */
    record Group(String labelKey, List<Row> rows) {
    }

    /**
     * The page. {@code oldest} is the age of the oldest counted balance and {@code staleRows} the counted accounts that are stale, each
     * with its reason; {@code unknown} names the accounts without a balance; {@code chart} is null when there is nothing to draw.
     */
    record Page(boolean hasAccounts, Figure total, List<Part> kinds, List<Part> scopes, List<Group> groups, List<String> unknown,
            AccountViews.BalanceView oldest, List<Row> staleRows, LineChart chart, boolean hasBusinessCurrent, String chartEnd) {

        /** Whether the line stops before today (an account counted had no current balance after that day). */
        public boolean hasChartEnd() {
            return chartEnd != null;
        }

        public boolean hasOldest() {
            return oldest != null;
        }

        public boolean hasStale() {
            return !staleRows.isEmpty();
        }

        public boolean hasUnknown() {
            return !unknown.isEmpty();
        }

        public String unknownNames() {
            return String.join(", ", unknown);
        }

        public boolean hasChart() {
            return chart != null;
        }
    }

    static Page page(NetWorthService.Wealth wealth) {
        LocalDate today = wealth.today();
        List<Row> rows = wealth.lines().stream().map(line -> row(line, today)).toList();
        List<Group> groups = new ArrayList<>();
        for (String code : NetWorth.KINDS) {
            List<Row> of = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (wealth.lines().get(i).account().kind().code().equals(code)) {
                    of.add(rows.get(i));
                }
            }
            if (!of.isEmpty()) {
                groups.add(new Group("kind." + code, of));
            }
        }
        Optional<LocalDate> oldest = wealth.oldest();
        NetWorth.Figure total = wealth.figures().total();
        LineChart chart = wealth.history().completeDays() < 2 ? null : LineChart.of(wealth.history().segments(), false).orElse(null);
        return new Page(!rows.isEmpty(), figure(total, false), wealth.figures().kinds().stream()
                .map(part -> new Part("kind." + part.key(), figure(part.figure(), part.key().equals(Kind.DEBT.code())))).toList(),
                wealth.figures().scopes().stream().map(part -> new Part("scope." + part.key(), figure(part.figure(), false))).toList(), groups,
                wealth.figures().unknown(), oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.eur(0), day, null), today)).orElse(null),
                rows.stream().filter(row -> row.stale() != null).toList(), chart, rows.stream().anyMatch(Row::businessCurrent), chartEnd(wealth, chart));
    }

    /** The last day the line is drawn, when that is before today: the reader is told why the line does not reach the figure above it. */
    private static String chartEnd(NetWorthService.Wealth wealth, LineChart chart) {
        if (chart == null) {
            return null;
        }
        LocalDate last = wealth.history().segments().getLast().to();
        return last.isBefore(wealth.today()) ? last.toString() : null;
    }

    private static Figure figure(NetWorth.Figure figure, boolean owed) {
        return switch (figure.status()) {
            case KNOWN -> new Figure(Money.eur(figure.cents()).format(), null, figure.cents() < 0, owed);
            case UNKNOWN -> new Figure(null, "wealth.hidden.unknown", false, owed);
            case TOO_LARGE -> new Figure(null, "wealth.hidden.tooLarge", false, owed);
        };
    }

    private static Row row(NetWorthService.Line line, LocalDate today) {
        AccountViews.BalanceView balance = line.hasBalance()
                ? AccountViews.balance(new BalanceEntry(line.account().id(), line.account().id(), line.balance(), line.date(), null), today)
                : null;
        return new Row(line.account().id(), line.account().name(), balance, AccountViews.stale(line.stale().orElse(null)), line.debt(),
                line.account().scope() == Scope.BUSINESS && line.account().kind() == Kind.CURRENT);
    }
}
