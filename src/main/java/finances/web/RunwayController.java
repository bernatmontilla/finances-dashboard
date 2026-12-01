package finances.web;

import finances.accounts.AccountService;
import finances.sync.FreshnessService;
import finances.sync.RunwayService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The runway page (issue #127). Only reads: a GET stores nothing, and asks neither the bank nor a source for anything. The figures are
 * {@code finances.money.Runway}, fed by {@link RunwayService}; this class shows them.
 */
@Controller
class RunwayController {

    private final RunwayService runway;
    private final AccountService accounts;
    private final FreshnessService freshness;

    RunwayController(RunwayService runway, AccountService accounts, FreshnessService freshness) {
        this.runway = runway;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/runway")
    String runway(Model model) {
        RunwayService.Estimate estimate = runway.estimate();
        model.addAttribute("page", RunwayViews.page(estimate, RunwayViews.basis(estimate, accounts, freshness), accounts.today(),
                accounts.zone()));
        return "runway";
    }
}
