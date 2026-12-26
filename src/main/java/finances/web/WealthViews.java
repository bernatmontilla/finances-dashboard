package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.DebtTotal;
import finances.money.InvestmentResult;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import finances.sync.NetWorthService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the wealth page shows (issue #265): the figures come from {@code NetWorth} through {@code NetWorthService}; this class only formats
 * them and picks message keys. It adds no amounts, and nothing here logs.
 */
final class WealthViews {

    private static final String HIDDEN_UNKNOWN = "wealth.hidden.unknown";
    private static final String HIDDEN_BUSINESS = "wealth.hidden.business";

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

    /**
     * An account in use: its newest balance with its age (null while it has none), why it is stale, whether it is a business current account and, when
     * it does not count in net worth, the message key of why ({@code notCountedKey}, else null).
     */
    record Row(long id, String name, AccountViews.BalanceView balance, AccountViews.StaleView stale, boolean debt, boolean businessCurrent, String notCountedKey) {

        public boolean counted() {
            return notCountedKey == null;
        }
    }

    /**
     * How the business counts, in one sentence ({@code howKey}). {@code available} is Business available with its age and {@code stale} why it is out of date,
     * both null when it does not count or is not known; {@code unknown} says it should count and is not known.
     */
    record Business(String howKey, AccountViews.BalanceView available, AccountViews.StaleView stale, boolean unknown) {

        public boolean hasAvailable() {
            return available != null;
        }
    }

    /** The accounts of one kind, under its label. */
    record Group(String labelKey, List<Row> rows) {
    }

    /** An investment account that is not in the total, with the message key of why. */
    record LeftOut(String name, String reasonKey) {
    }

    /**
     * The total gain or loss of the investment accounts (issue #281). {@code gain} has the amount, or the key of why there is none;
     * {@code putIn}, {@code putInSince} (issue #334: put in after the newest values, not in the gain yet) and {@code percent} are null when
     * they cannot be worked out. {@code oldest} is the age of the oldest value counted and
     * {@code staleRows} the counted accounts that are stale; accounts left out add neither.
     */
    record Investments(Figure gain, String putIn, String putInSince, String percent, int counted, int accounts, List<LeftOut> leftOut,
            AccountViews.BalanceView oldest, List<Row> staleRows, List<ScopeGain> scopes, LineChart chart, String chartEnd) {

        /** Whether there is a chart of the value and the amount put in (issue #333). */
        public boolean hasChart() {
            return chart != null;
        }

        /** Whether the value line stops before today (a counted account had no current value after that day). */
        public boolean hasChartEnd() {
            return chartEnd != null;
        }

        /** Whether the gain is split per scope: only when both scopes have an investment account (otherwise the split is the total). */
        public boolean hasScopes() {
            return scopes.size() > 1;
        }

        public boolean partial() {
            return counted > 0 && counted < accounts;
        }

        public boolean hasPutIn() {
            return putIn != null;
        }

        public boolean hasPutInSince() {
            return putInSince != null;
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

    /** The gain or loss of the investment accounts of one scope (issue #332), with how many of the scope's accounts it covers. */
    record ScopeGain(String labelKey, Figure gain, int counted, int accounts) {

        public boolean partial() {
            return counted > 0 && counted < accounts;
        }
    }

    /** The interest of one year of one debt, or the reason it has none; {@code from} is a month ({@code March 2027}, as shown) when the figure is of fewer than twelve months. */
    record Cell(String amount, String from, String reasonKey) {

        public boolean shown() {
            return amount != null;
        }

        public boolean hasFrom() {
            return from != null;
        }
    }

    /** The interest of one debt in one year, with the year as text (a number would be shown with a thousands separator). */
    record YearCell(String year, Cell cell) {
    }

    /** One debt in the details: the interest of both years, this year first, and the payoff month ({@code payoffMonth}) or the key of why there is none ({@code payoffKey}). */
    record DebtRow(long id, String name, List<YearCell> years, String payoffMonth, String payoffKey, Assumed assumed) {

        public boolean hasPayoffMonth() {
            return payoffMonth != null;
        }

        public boolean hasAssumed() {
            return assumed != null;
        }
    }

    /**
     * The months of a debt that took the monthly payment of the terms because no payment was linked (issue #563), the newest
     * {@link DebtViews#SHOWN_ASSUMED} named and the rest counted: {@code key} is {@code debt.assumed} or {@code debt.assumedMore}.
     */
    record Assumed(String key, String months, int earlier) {
    }

    /** The interest added up over a year: a figure or the key of why there is none, with how many debts it covers. */
    record DebtYear(String year, Figure figure, int counted, int debts, boolean missingMonths) {

        public boolean partial() {
            return counted > 0 && counted < debts;
        }
    }

    /** The interest still to pay (issue #338): a figure or the key of why there is none, with how many debts it covers of all. */
    record ToPay(Figure figure, int counted, int debts) {

        public boolean partial() {
            return counted > 0 && counted < debts;
        }
    }

    /**
     * The debt figures (issue #289). {@code freeMonth} is the month all debts are paid off, {@code nothingOwed} says no debt owes anything;
     * with neither, {@code withoutEnd} names the debts that have no payoff month, with the key of why. {@code oldest} is the age of the
     * oldest debt balance and {@code staleRows} the debt accounts with a balance that are stale. {@code linked}: the interest follows
     * payments the owner linked to transactions (issue #287), and the note says so.
     */
    record Debts(DebtYear thisYear, DebtYear lastYear, ToPay toPay, String freeMonth, boolean nothingOwed, List<LeftOut> withoutEnd, List<DebtRow> rows,
            AccountViews.BalanceView oldest, List<Row> staleRows, boolean linked) {

        public String noteKey() {
            return linked ? "wealth.debts.noteLinked" : "wealth.debts.note";
        }

        public boolean hasFreeMonth() {
            return freeMonth != null;
        }

        public boolean hasWithoutEnd() {
            return !withoutEnd.isEmpty();
        }

        public boolean hasOldest() {
            return oldest != null;
        }

        public boolean hasStale() {
            return !staleRows.isEmpty();
        }
    }

    /**
     * The page. {@code oldest} is the age of the oldest figure counted and {@code staleRows} the counted accounts that are stale, each
     * with its reason; {@code business} is null when there is no business; {@code unknown} names the accounts without a balance; {@code chart} is null when there is nothing to draw.
     */
    record Page(boolean hasAccounts, Figure total, List<Part> kinds, List<Part> scopes, List<Group> groups, List<String> unknown,
            AccountViews.BalanceView oldest, List<Row> staleRows, LineChart chart, boolean hasBusinessCurrent, String chartEnd, Investments investments,
            Debts debts, Business business, String availableSince, String availableSinceKey, String noChartKey) {

        /** Whether the line has days before Business available was known, on which the balances of the business accounts count, and days after. */
        public boolean hasAvailableSince() {
            return availableSince != null;
        }

        public boolean hasBusiness() {
            return business != null;
        }

        /** Whether an account and Business available are both unknown: the first is in the main sentence, this one gets its own. */
        public boolean businessUnknownToo() {
            return hasUnknown() && business != null && business.unknown();
        }

        /** Whether there is a debt account, so the section of the debt figures is there. */
        public boolean hasDebts() {
            return debts != null;
        }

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
            return !staleRows.isEmpty() || (business != null && business.stale() != null);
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

    /**
     * Net worth as the overview shows it (issue #307): the figure, the age of the oldest balance counted and whether any counted account is
     * stale. The details (which account, why) are on the wealth page. {@code oldest} is null while no counted account has a balance.
     */
    record Glance(Figure total, AccountViews.BalanceView oldest, boolean stale, boolean hasAccounts, List<String> unknown) {

        public boolean hasUnknown() {
            return !unknown.isEmpty();
        }

        public String unknownNames() {
            return String.join(", ", unknown);
        }

        public boolean hasOldest() {
            return oldest != null;
        }
    }

    static Glance glance(NetWorthService.Glance glance) {
        LocalDate today = glance.today();
        return new Glance(total(glance.figures()),
                glance.oldest().map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.ofCents(0), day, null), today)).orElse(null),
                glance.anyStale(), !glance.lines().isEmpty(), glance.figures().unknown());
    }

    static Page page(NetWorthService.Wealth wealth) {
        LocalDate today = wealth.today();
        List<Row> rows = wealth.lines().stream().map(line -> row(line, wealth.business(), today)).toList();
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
        boolean availableUnknown = wealth.business().available().filter(available -> !available.known()).isPresent();
        LineChart chart = wealth.history().completeDays() < 2 ? null : LineChart.of(wealth.history().segments(), false).orElse(null);
        return new Page(!rows.isEmpty(), total(wealth.figures()), wealth.figures().kinds().stream().map(part -> part.key().equals(NetWorth.AVAILABLE)
                        ? new Part("headline.business", figure(part.figure(), false, HIDDEN_BUSINESS))
                        : new Part("kind." + part.key(), figure(part.figure(), part.key().equals(Kind.DEBT.code())))).toList(),
                wealth.figures().scopes().stream().map(part -> new Part("scope." + part.key(), figure(part.figure(), false,
                        availableUnknown && part.key().equals(Scope.BUSINESS.code()) ? HIDDEN_BUSINESS : HIDDEN_UNKNOWN))).toList(), groups,
                wealth.figures().unknown(), oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.ofCents(0), day, null), today)).orElse(null),
                rows.stream().filter(row -> row.counted() && row.stale() != null).toList(), chart, rows.stream().anyMatch(Row::businessCurrent), chartEnd(wealth, chart),
                investments(wealth, rows, today), debts(wealth, rows, today), business(wealth.business(), today),
                chart == null ? null : wealth.availableSince().filter(wealth.history().segments().getFirst().from()::isBefore)
                        .filter(day -> !day.isAfter(wealth.history().segments().getLast().to())).map(DateText::longDate).orElse(null),
                wealth.balancesBefore() ? "wealth.history.business" : "wealth.history.businessNew",
                wealth.business().available().isPresent() && wealth.availableSince().isEmpty() ? "wealth.history.noBusinessDay" : "wealth.history.notEnough");
    }

    /** Null when there is no business. */
    private static Business business(NetWorthService.Business business, LocalDate today) {
        if (!business.present()) {
            return null;
        }
        NetWorthService.Available available = business.available().orElse(null);
        boolean known = available != null && available.known();
        return new Business("wealth.business.how." + business.how().value(),
                known ? AccountViews.balance(new BalanceEntry(0, 0, available.amount(), available.date(), null), today) : null,
                known ? AccountViews.stale(available.stale().orElse(null)) : null, available != null && !known);
    }

    /** Null when there is no investment account. The age and the stale marks are those of the accounts counted in the total only. */
    private static Investments investments(NetWorthService.Wealth wealth, List<Row> rows, LocalDate today) {
        InvestmentTotal.Outcome outcome = wealth.investments();
        if (outcome.accounts() == 0) {
            return null;
        }
        Figure gain = switch (outcome.status()) {
            case KNOWN -> new Figure(Money.ofCents(outcome.gain()).format(), null, outcome.gain() < 0, false);
            case NONE -> new Figure(null, "wealth.investments.none", false, false);
            case TOO_LARGE -> new Figure(null, "wealth.investments.tooLarge", false, false);
        };
        boolean known = outcome.status() == InvestmentTotal.Status.KNOWN;
        List<NetWorthService.Line> counted = wealth.lines().stream().filter(line -> outcome.counted().contains(line.account().id())).toList();
        Optional<LocalDate> oldest = counted.stream().filter(NetWorthService.Line::hasBalance).map(NetWorthService.Line::date).min(java.util.Comparator.naturalOrder());
        List<Row> staleRows = rows.stream().filter(row -> row.stale() != null && outcome.counted().contains(row.id())).toList();
        Map<InvestmentTotal.Reason, String> keys = Map.of(InvestmentTotal.Reason.NO_VALUE, "wealth.investments.reason.noValue",
                InvestmentTotal.Reason.NO_PUT_IN, "wealth.investments.reason.noPutIn", InvestmentTotal.Reason.TOO_LARGE, "wealth.investments.reason.tooLarge");
        return new Investments(gain, known && outcome.putIn().isPresent() ? Money.ofCents(outcome.putIn().getAsLong()).format() : null,
                known && outcome.putInSince().isPresent() ? Money.ofCents(outcome.putInSince().getAsLong()).format() : null,
                known && outcome.tenthsOfPercent().isPresent() ? InvestmentResult.percent(outcome.tenthsOfPercent().getAsLong()) : null,
                outcome.counted().size(), outcome.accounts(),
                outcome.leftOut().stream().map(left -> new LeftOut(left.name(), keys.get(left.reason()))).toList(),
                oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.ofCents(0), day, null), today)).orElse(null), staleRows,
                wealth.investmentsByScope().stream().map(WealthViews::scopeGain).toList(), investmentChart(wealth), investmentChartEnd(wealth));
    }

    /** The value of the investment accounts and the amount put in, as two lines on one scale; null while fewer than two days have a value for every account. */
    private static LineChart investmentChart(NetWorthService.Wealth wealth) {
        NetWorthService.InvestmentsOverTime over = wealth.investmentsOverTime();
        if (over.value().completeDays() < 2) {
            return null;
        }
        return LineChart.of(over.value().segments(), over.putIn().map(List::of).orElse(List.of()), false).orElse(null);
    }

    private static String investmentChartEnd(NetWorthService.Wealth wealth) {
        NetWorthService.InvestmentsOverTime over = wealth.investmentsOverTime();
        if (over.value().completeDays() < 2) {
            return null;
        }
        LocalDate last = over.value().segments().getLast().to();
        return last.isBefore(wealth.today()) ? DateText.longDate(last) : null;
    }

    private static ScopeGain scopeGain(NetWorthService.ScopeInvestments scope) {
        InvestmentTotal.Outcome outcome = scope.outcome();
        Figure gain = switch (outcome.status()) {
            case KNOWN -> new Figure(Money.ofCents(outcome.gain()).format(), null, outcome.gain() < 0, false);
            case NONE -> new Figure(null, "wealth.investments.scope.none", false, false);
            case TOO_LARGE -> new Figure(null, "wealth.investments.scope.tooLarge", false, false);
        };
        return new ScopeGain("scope." + scope.scope().code(), gain, outcome.counted().size(), outcome.accounts());
    }

    /** Null when there is no debt account. The age and the stale marks are those of the debt accounts that have a balance. */
    private static Debts debts(NetWorthService.Wealth wealth, List<Row> rows, LocalDate today) {
        DebtTotal.Outcome outcome = wealth.debts();
        if (outcome.debts().isEmpty()) {
            return null;
        }
        List<NetWorthService.Line> withBalance = wealth.lines().stream().filter(line -> line.debt() && line.hasBalance()).toList();
        Optional<LocalDate> oldest = withBalance.stream().map(NetWorthService.Line::date).min(java.util.Comparator.naturalOrder());
        List<Row> staleRows = rows.stream().filter(row -> row.debt() && row.stale() != null).toList();
        DebtTotal.DebtFree free = outcome.debtFree();
        return new Debts(debtYear(outcome.thisYear(), today.getYear()), debtYear(outcome.lastYear(), today.getYear() - 1), toPay(outcome.toPay()),
                free.status() == DebtTotal.FreeStatus.MONTH ? DateText.monthAndYear(free.month()) : null, free.status() == DebtTotal.FreeStatus.NOTHING_OWED,
                free.withoutEnd().stream().map(debt -> new LeftOut(debt.name(), reasonKey(debt.payoff().reason()))).toList(),
                outcome.debts().stream().map(debt -> debtRow(debt, today.getYear(), wealth.debtsAssumed().getOrDefault(debt.id(), List.of()))).toList(),
                oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.ofCents(0), day, null), today)).orElse(null), staleRows,
                wealth.debtsLinked());
    }

    private static DebtYear debtYear(DebtTotal.Year year, int number) {
        Figure figure = switch (year.status()) {
            case KNOWN -> new Figure(Money.ofCents(year.cents()).format(), null, false, false);
            case NONE -> new Figure(null, "wealth.debts.interest.none", false, false);
            case TOO_LARGE -> new Figure(null, "wealth.debts.interest.tooLarge", false, false);
        };
        return new DebtYear(Integer.toString(number), figure, year.counted(), year.debts(), year.missingMonths());
    }

    private static ToPay toPay(DebtTotal.Year year) {
        Figure figure = switch (year.status()) {
            case KNOWN -> new Figure(Money.ofCents(year.cents()).format(), null, false, false);
            case NONE -> new Figure(null, "wealth.debts.toPay.none", false, false);
            case TOO_LARGE -> new Figure(null, "wealth.debts.toPay.tooLarge", false, false);
        };
        return new ToPay(figure, year.counted(), year.debts());
    }

    private static DebtRow debtRow(DebtTotal.Debt debt, int thisYear, List<YearMonth> assumedMonths) {
        DebtTotal.Payoff payoff = debt.payoff();
        String month = payoff.hasEnd() && !payoff.owesNothing() ? DateText.monthAndYear(payoff.month()) : null;
        String key = payoff.hasEnd() ? (payoff.owesNothing() ? "wealth.debts.paid" : null) : reasonKey(payoff.reason());
        return new DebtRow(debt.id(), debt.name(), List.of(new YearCell(Integer.toString(thisYear), cell(debt.thisYear())),
                new YearCell(Integer.toString(thisYear - 1), cell(debt.lastYear()))), month, key, assumed(assumedMonths));
    }

    private static Assumed assumed(List<YearMonth> months) {
        if (months.isEmpty()) {
            return null;
        }
        int earlier = Math.max(0, months.size() - DebtViews.SHOWN_ASSUMED);
        String named = String.join(", ", months.subList(earlier, months.size()).stream().map(DateText::monthAndYear).toList());
        return new Assumed(earlier == 0 ? "debt.assumed" : "debt.assumedMore", named, earlier);
    }

    private static Cell cell(DebtTotal.Interest interest) {
        if (!interest.counted()) {
            return new Cell(null, null, reasonKey(interest.reason()));
        }
        return new Cell(Money.ofCents(interest.cents()).format(), interest.startsLate() ? DateText.monthAndYear(interest.from()) : null, null);
    }

    private static String reasonKey(DebtTotal.Reason reason) {
        return "wealth.debts.reason." + switch (reason) {
            case NO_BALANCE -> "noBalance";
            case NO_TERMS -> "noTerms";
            case NO_MONTH -> "noMonth";
            case TOO_LARGE -> "tooLarge";
            case DOES_NOT_COVER -> "doesNotCover";
            case PAUSED_NO_END -> "pausedNoEnd";
            case TOO_LONG -> "tooLong";
        };
    }

    /** The last day the line is drawn, when that is before today: the reader is told why the line does not reach the figure above it. */
    private static String chartEnd(NetWorthService.Wealth wealth, LineChart chart) {
        if (chart == null) {
            return null;
        }
        LocalDate last = wealth.history().segments().getLast().to();
        return last.isBefore(wealth.today()) ? DateText.longDate(last) : null;
    }

    /** The net worth; when it is not known and every account has a balance, it is Business available that is missing. */
    private static Figure total(NetWorth.Today figures) {
        return figure(figures.total(), false, figures.unknown().isEmpty() ? HIDDEN_BUSINESS : HIDDEN_UNKNOWN);
    }

    private static Figure figure(NetWorth.Figure figure, boolean owed) {
        return figure(figure, owed, HIDDEN_UNKNOWN);
    }

    private static Figure figure(NetWorth.Figure figure, boolean owed, String unknownKey) {
        return switch (figure.status()) {
            case KNOWN -> new Figure(Money.ofCents(figure.cents()).format(), null, figure.cents() < 0, owed);
            case UNKNOWN -> new Figure(null, unknownKey, false, owed);
            case TOO_LARGE -> new Figure(null, "wealth.hidden.tooLarge", false, owed);
        };
    }

    private static Row row(NetWorthService.Line line, NetWorthService.Business business, LocalDate today) {
        AccountViews.BalanceView balance = line.hasBalance()
                ? AccountViews.balance(new BalanceEntry(line.account().id(), line.account().id(), line.balance(), line.date(), null), today)
                : null;
        return new Row(line.account().id(), line.account().name(), balance, AccountViews.stale(line.stale().orElse(null)), line.debt(),
                line.account().scope() == Scope.BUSINESS && line.account().kind() == Kind.CURRENT,
                line.counted() ? null : "wealth.notCounted." + business.how().value());
    }
}
