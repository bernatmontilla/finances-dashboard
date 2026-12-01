package finances.web;

import finances.accounts.AccountService;
import finances.sync.ForecastService;
import finances.sync.FreshnessService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The forecast page (issue #122). Only reads: a GET stores nothing, and asks neither the bank nor a source for anything. The figures are
 * {@code finances.money.Forecast}, fed by {@link ForecastService}; this class shows them.
 */
@Controller
class ForecastController {

    private final ForecastService forecast;
    private final AccountService accounts;
    private final FreshnessService freshness;

    ForecastController(ForecastService forecast, AccountService accounts, FreshnessService freshness) {
        this.forecast = forecast;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/forecast")
    String forecast(Model model) {
        ForecastService.Estimate estimate = forecast.estimate();
        model.addAttribute("page", ForecastViews.page(forecast, estimate, accounts.zone(), accounts.today(), accounts.latestBankBalances(),
                ForecastViews.basis(estimate, accounts, freshness)));
        return "forecast";
    }
}
