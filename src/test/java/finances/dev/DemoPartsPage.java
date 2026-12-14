package finances.dev;

import finances.web.DemoPartsViews;
import finances.web.ThemeChoice;
import java.time.LocalDate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * The parts page of the new look (issue #722): every shared part once, with fictional data, at {@code /demo/parts}. Test scope: the demo registers
 * it (see {@link DemoApplication}) as a source of its own, so it carries {@code @RequestMapping} and not a stereotype that the component scan of the tests would find; the jar and the application's own component scan never see it, and nothing in {@code src/main} refers to it.
 */
@RequestMapping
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
