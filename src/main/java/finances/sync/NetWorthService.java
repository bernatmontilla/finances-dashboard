package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.BalanceEntry;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.Source;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.money.InvestmentResult;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;

/**
 * The wealth page (issue #265, {@code docs/decisions/265-wealth-page.md}): gathers the facts and hands them to {@link NetWorth}, where the
 * rules are. It decides only <i>which</i> facts count: the newest balance of every active account (both scopes, all four kinds; archived
 * accounts and the bookkeeping account never), and for the history each account's daily balances carried the way the account chart
 * carries them ({@link BalanceSeries}). How old a figure is and why it is stale is what the sources already say (hard rule 9). Read only:
 * it stores nothing, asks nobody for anything, and logs nothing (hard rule 11).
 */
@Service
public class NetWorthService {

    private final AccountService accounts;
    private final FreshnessService freshness;
    private final InvestmentService investments;

    NetWorthService(AccountService accounts, FreshnessService freshness, InvestmentService investments) {
        this.accounts = accounts;
        this.freshness = freshness;
        this.investments = investments;
    }

    /** One counted account with its newest balance ({@code balance} and {@code date} are null while it has none) and why it is stale. */
    public record Line(Account account, Money balance, LocalDate date, Optional<Freshness.Stale> stale) {

        public boolean hasBalance() {
            return balance != null;
        }

        public boolean debt() {
            return account.kind() == Kind.DEBT;
        }
    }

    /** What the wealth page shows: the counted accounts, today's figures, the history and the total gain or loss of the investment accounts. */
    public record Wealth(LocalDate today, List<Line> lines, NetWorth.Today figures, NetWorth.History history, InvestmentTotal.Outcome investments) {

        /** The oldest balance date of the counted accounts, empty when none has a balance. */
        public Optional<LocalDate> oldest() {
            return lines.stream().filter(Line::hasBalance).map(Line::date).min(Comparator.naturalOrder());
        }

        public boolean anyStale() {
            return lines.stream().anyMatch(line -> line.stale().isPresent());
        }
    }

    public Wealth wealth() {
        LocalDate today = accounts.today();
        List<Line> lines = new ArrayList<>();
        for (AccountSummary summary : accounts.list(false)) {
            Account account = summary.account();
            if (account.source() == Source.BOOKKEEPING) {
                continue; // it holds no balance
            }
            BalanceEntry latest = summary.latest().orElse(null);
            lines.add(new Line(account, latest == null ? null : latest.amount(), latest == null ? null : latest.date(),
                    freshness.standing(account, latest)));
        }
        lines.sort(Comparator.comparing((Line line) -> line.account().name().toLowerCase(Locale.ROOT)).thenComparingLong(line -> line.account().id()));
        List<NetWorth.Item> items = lines.stream().map(line -> new NetWorth.Item(line.account().id(), line.account().name(),
                line.account().kind().code(), line.account().scope().code(), line.debt(),
                line.hasBalance() ? OptionalLong.of(line.balance().cents()) : OptionalLong.empty())).toList();
        List<NetWorth.Line> series = new ArrayList<>();
        for (Line line : lines) {
            List<BalanceSeries.DayValue> values = accounts.dailyHistory(line.account().id()).stream()
                    .map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList();
            series.add(new NetWorth.Line(line.debt(), BalanceSeries.of(values, today, freshness.limitDays(line.account()))));
        }
        return new Wealth(today, List.copyOf(lines), NetWorth.today(items), NetWorth.overTime(series), investmentTotal(lines));
    }

    /** The total gain or loss (issue #281): each counted investment account's own {@link InvestmentResult}, added up by {@link InvestmentTotal}. */
    private InvestmentTotal.Outcome investmentTotal(List<Line> lines) {
        List<InvestmentTotal.Item> items = new ArrayList<>();
        for (Line line : lines) {
            if (line.account().kind() != Kind.INVESTMENT) {
                continue;
            }
            List<InvestmentResult.Flow> flows = investments.flows(line.account().id()).stream()
                    .map((InvestmentFlow flow) -> new InvestmentResult.Flow(flow.date(), flow.amount().cents())).toList();
            InvestmentResult result = InvestmentResult.of(flows, line.hasBalance() ? new InvestmentResult.Value(line.date(), line.balance().cents()) : null);
            items.add(new InvestmentTotal.Item(line.account().id(), line.account().name(), line.hasBalance(), result));
        }
        return InvestmentTotal.of(items);
    }
}
