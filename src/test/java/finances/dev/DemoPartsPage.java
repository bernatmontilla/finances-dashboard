package finances.dev;

import finances.web.DemoPartsViews;
import finances.web.ThemeChoice;
import java.time.LocalDate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The parts page of the new look (issue #722): every shared part once, with fictional data, at {@code /demo/parts}. Test scope: the demo registers
 * it by starting the application with {@code --finances.demo.parts=true} (see {@link DemoApplication}); without that property the bean does not exist, so no test and no installation has the route. The jar never sees it, and nothing in {@code src/main} refers to it.
 */
@Controller
@ConditionalOnProperty(name = "finances.demo.parts", havingValue = "true")
public class DemoPartsPage {

    private final ThemeChoice theme;

    public DemoPartsPage(ThemeChoice theme) {
        this.theme = theme;
    }

    @GetMapping("/demo/parts")
    public String parts(Model model) {
        model.addAttribute("theme", theme.value());
        LocalDate today = LocalDate.now();
        model.addAttribute("balance", DemoPartsViews.balance(today, 0));
        model.addAttribute("staleBalance", DemoPartsViews.balance(today, 90));
        model.addAttribute("stale", DemoPartsViews.stale(90));
        return "parts";
    }
}
