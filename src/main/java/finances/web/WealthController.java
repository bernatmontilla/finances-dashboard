package finances.web;

import finances.sync.NetWorthService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The wealth page (issue #265). Only reads: a GET stores nothing, and asks neither the bank nor a source for anything. The figures are
 * {@code finances.money.NetWorth}, fed by {@link NetWorthService}; this class shows them.
 */
@Controller
class WealthController {

    private final NetWorthService netWorth;

    WealthController(NetWorthService netWorth) {
        this.netWorth = netWorth;
    }

    @GetMapping("/wealth")
    String wealth(Model model) {
        model.addAttribute("page", WealthViews.page(netWorth.wealth()));
        return "wealth";
    }
}
