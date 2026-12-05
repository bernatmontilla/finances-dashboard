package finances.web;

import finances.accounts.AccountService;
import finances.sync.BusinessRunwayService;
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
    private final BusinessRunwayService businessRunway;

    RunwayController(RunwayService runway, AccountService accounts, FreshnessService freshness, BusinessRunwayService businessRunway) {
        this.runway = runway;
        this.accounts = accounts;
        this.freshness = freshness;
        this.businessRunway = businessRunway;
    }

    @GetMapping("/runway")
    String runway(Model model) {
        RunwayService.Estimate estimate = runway.estimate();
        model.addAttribute("page", RunwayViews.page(estimate, RunwayViews.basis(estimate, accounts, freshness), accounts.today(),
                accounts.zone()));
        // The business runway (issue #292): only with an after-tax source, which is what Business available is.
        model.addAttribute("business", businessRunway.estimate().map(business -> RunwayViews.business(business, accounts, freshness)).orElse(null));
        return "runway";
    }
}
