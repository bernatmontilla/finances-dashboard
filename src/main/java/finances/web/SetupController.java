package finances.web;

import finances.settings.SetupListService;
import finances.sync.BankStatus;
import finances.sync.FirstSetup;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** The first setup list on a page of its own, and hiding it on Today or showing it there again. */
@Controller
class SetupController {

    private final FirstSetup setup;
    private final SetupListService list;
    private final BankStatus bank;

    SetupController(FirstSetup setup, SetupListService list, BankStatus bank) {
        this.setup = setup;
        this.list = list;
        this.bank = bank;
    }

    @GetMapping("/setup")
    String page(Model model) {
        model.addAttribute("setup", SetupViews.all(setup.steps(), list.hiddenAt().isPresent(), bankReady(bank)));
        return "setup";
    }

    @PostMapping("/setup/hide")
    String hide() {
        list.hide();
        return "redirect:/?setupList=hidden";
    }

    @PostMapping("/setup/show")
    String show() {
        list.show();
        return "redirect:/setup";
    }

    /** Whether the page to choose a bank works: the application and the address the bank sends the browser back to are set. */
    static boolean bankReady(BankStatus bank) {
        return bank.applicationConfigured() && bank.redirectConfigured();
    }
}
