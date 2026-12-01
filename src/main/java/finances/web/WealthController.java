package finances.web;

import finances.accounts.AccountService;
import finances.sync.FreshnessService;
import finances.sync.NetWorthService;
import finances.sync.RunwayService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The wealth page (issue #265). Only reads: a GET stores nothing, and asks neither the bank nor a source for anything. The figures are
 * {@code finances.money.NetWorth}, fed by {@link NetWorthService}; this class shows them. The savings goals listed beside them (issue #285) never feed a figure.
 */
@Controller
class WealthController {

    private final NetWorthService netWorth;
    private final GoalBlocks goalBlocks;

    private final RunwayService runway;
    private final AccountService accounts;
    private final FreshnessService freshness;

    WealthController(NetWorthService netWorth, GoalBlocks goalBlocks, RunwayService runway, AccountService accounts,
            FreshnessService freshness) {
        this.netWorth = netWorth;
        this.goalBlocks = goalBlocks;
        this.runway = runway;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/wealth")
    String wealth(Model model) {
        model.addAttribute("page", WealthViews.page(netWorth.wealth()));
        // The private runway line of the overview (issue #293): the same helper, so the two cannot drift apart.
        model.addAttribute("runway", RunwayViews.line(runway.estimate(false), accounts, freshness));
        model.addAttribute("goalBlocks", goalBlocks.forWealth());
        return "wealth";
    }
}
