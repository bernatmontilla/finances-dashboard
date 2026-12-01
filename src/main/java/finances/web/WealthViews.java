package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.InvestmentResult;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import finances.sync.NetWorthService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    /** An investment account that is not in the total, with the message key of why. */
    record LeftOut(String name, String reasonKey) {
    }

    /**
     * The total gain or loss of the investment accounts (issue #281). {@code gain} has the amount, or the key of why there is none;
     * {@code putIn} and {@code percent} are null when they cannot be worked out. {@code oldest} is the age of the oldest value counted and
     * {@code staleRows} the counted accounts that are stale; accounts left out add neither.
     */
    record Investments(Figure gain, String putIn, String percent, int counted, int accounts, List<LeftOut> leftOut,
            AccountViews.BalanceView oldest, List<Row> staleRows) {

        public boolean partial() {
            return counted > 0 && counted < accounts;
        }

        public boolean hasPutIn() {
            return putIn != null;
        }

        public boolean hasPercent() {
            return percent != null;
        }

        public boolean hasLeftOut() {
            return !leftOut.isEmpty();
        }

        public boolean hasOldest() {
            return oldest != null;
        }

        public boolean hasStale() {
            return !staleRows.isEmpty();
        }
    }

    /**
     * The page. {@code oldest} is the age of the oldest counted balance and {@code staleRows} the counted accounts that are stale, each
     * with its reason; {@code unknown} names the accounts without a balance; {@code chart} is null when there is nothing to draw.
     */
    record Page(boolean hasAccounts, Figure total, List<Part> kinds, List<Part> scopes, List<Group> groups, List<String> unknown,
            AccountViews.BalanceView oldest, List<Row> staleRows, LineChart chart, boolean hasBusinessCurrent, String chartEnd, Investments investments) {

        /** Whether there is an investment account, so the section of the total gain or loss is there. */
        public boolean hasInvestments() {
            return investments != null;
        }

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
                rows.stream().filter(row -> row.stale() != null).toList(), chart, rows.stream().anyMatch(Row::businessCurrent), chartEnd(wealth, chart),
                investments(wealth, rows, today));
    }

    /** Null when there is no investment account. The age and the stale marks are those of the accounts counted in the total only. */
    private static Investments investments(NetWorthService.Wealth wealth, List<Row> rows, LocalDate today) {
        InvestmentTotal.Outcome outcome = wealth.investments();
        if (outcome.accounts() == 0) {
            return null;
        }
        Figure gain = switch (outcome.status()) {
            case KNOWN -> new Figure(Money.eur(outcome.gain()).format(), null, outcome.gain() < 0, false);
            case NONE -> new Figure(null, "wealth.investments.none", false, false);
            case TOO_LARGE -> new Figure(null, "wealth.investments.tooLarge", false, false);
        };
        boolean known = outcome.status() == InvestmentTotal.Status.KNOWN;
        List<NetWorthService.Line> counted = wealth.lines().stream().filter(line -> outcome.counted().contains(line.account().id())).toList();
        Optional<LocalDate> oldest = counted.stream().filter(NetWorthService.Line::hasBalance).map(NetWorthService.Line::date).min(java.util.Comparator.naturalOrder());
        List<Row> staleRows = rows.stream().filter(row -> row.stale() != null && outcome.counted().contains(row.id())).toList();
        Map<InvestmentTotal.Reason, String> keys = Map.of(InvestmentTotal.Reason.NO_VALUE, "wealth.investments.reason.noValue",
                InvestmentTotal.Reason.NO_PUT_IN, "wealth.investments.reason.noPutIn", InvestmentTotal.Reason.TOO_LARGE, "wealth.investments.reason.tooLarge");
        return new Investments(gain, known && outcome.putIn().isPresent() ? Money.eur(outcome.putIn().getAsLong()).format() : null,
                known && outcome.tenthsOfPercent().isPresent() ? InvestmentResult.percent(outcome.tenthsOfPercent().getAsLong()) : null,
                outcome.counted().size(), outcome.accounts(),
                outcome.leftOut().stream().map(left -> new LeftOut(left.name(), keys.get(left.reason()))).toList(),
                oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.eur(0), day, null), today)).orElse(null), staleRows);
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
