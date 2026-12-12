package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.AccountGoals;
import finances.accounts.AccountService;
import finances.accounts.SavingsGoal;
import finances.accounts.SavingsGoalException;
import finances.accounts.SavingsGoalService;
import finances.money.AmountFormatException;
import finances.money.Money;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The savings goals pages (issue #126). Rules live in {@code SavingsGoalService} and {@code finances.money.Saving}; this class reads the
 * forms, calls them and shows what they refuse as message keys. A refused form is shown again, filled in, with status 400. A goal moves
 * no money and feeds no headline number; nothing here adds or compares amounts.
 */
@Controller
class GoalsController {

    private final SavingsGoalService goals;
    private final AccountService accounts;
    private final GoalBlocks blocks;

    GoalsController(SavingsGoalService goals, AccountService accounts, GoalBlocks blocks) {
        this.goals = goals;
        this.accounts = accounts;
        this.blocks = blocks;
    }

    // ----- the list and the form to add a goal

    @GetMapping("/goals")
    String list(@RequestParam(defaultValue = "") String account, Model model) {
        return listPage(model, account, "", "", "", "");
    }

    @PostMapping("/goals")
    String create(@RequestParam(defaultValue = "") String account, @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "") String target, @RequestParam(defaultValue = "") String date,
            @RequestParam(defaultValue = "") String share, Model model, HttpServletResponse response) {
        try {
            long accountId = accountId(account);
            goals.add(accountId, name, SavingsGoalService.parseTarget(target), SavingsGoalService.parseDate(date),
                    SavingsGoalService.parseShare(share));
            return "redirect:/goals";
        } catch (SavingsGoalException | AmountFormatException e) {
            String view = refused(response, model, e, listPage(model, account, name, target, date, share), "goal");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField",
                        FieldErrors.firstBadAmount(new FieldErrors.Amount("target", target, false), new FieldErrors.Amount("share", share, true)));
            }
            return view;
        }
    }

    // ----- one goal

    @GetMapping("/goals/{id}/edit")
    String editForm(@PathVariable long id, Model model) {
        SavingsGoal goal = found(id);
        return form(model, goal, goal.name(), plain(goal.target()), goal.targetDate() == null ? "" : goal.targetDate().toString(),
                goal.share() == null ? "" : plain(goal.share()));
    }

    @PostMapping("/goals/{id}")
    String update(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String target,
            @RequestParam(defaultValue = "") String date, @RequestParam(defaultValue = "") String share, Model model,
            HttpServletResponse response) {
        SavingsGoal goal = found(id);
        try {
            goals.update(id, name, SavingsGoalService.parseTarget(target), SavingsGoalService.parseDate(date),
                    SavingsGoalService.parseShare(share));
            return "redirect:/goals";
        } catch (SavingsGoalException | AmountFormatException e) {
            String view = refused(response, model, e, form(model, goal, name, target, date, share), "goal");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField",
                        FieldErrors.firstBadAmount(new FieldErrors.Amount("target", target, false), new FieldErrors.Amount("share", share, true)));
            }
            return view;
        }
    }

    @PostMapping("/goals/{id}/pause")
    String pause(@PathVariable long id, Model model, HttpServletResponse response) {
        return change(id, model, response, () -> goals.pause(id));
    }

    @PostMapping("/goals/{id}/resume")
    String resume(@PathVariable long id, Model model, HttpServletResponse response) {
        return change(id, model, response, () -> goals.resume(id));
    }

    @PostMapping("/goals/{id}/reached")
    String reached(@PathVariable long id, Model model, HttpServletResponse response) {
        return change(id, model, response, () -> goals.markReached(id));
    }

    @PostMapping("/goals/{id}/reopen")
    String reopen(@PathVariable long id, Model model, HttpServletResponse response) {
        return change(id, model, response, () -> goals.reopen(id));
    }

    @PostMapping("/goals/{id}/remove")
    String remove(@PathVariable long id, Model model, HttpServletResponse response) {
        return change(id, model, response, () -> goals.remove(id));
    }

    // ----- pages

    private String listPage(Model model, String account, String name, String target, String date, String share) {
        List<GoalViews.Block> shown = new ArrayList<>();
        for (AccountGoals each : goals.everyAccountWithGoals()) {
            shown.add(blocks.block(each));
        }
        model.addAttribute("blocks", shown);
        model.addAttribute("accountsToChoose", goals.eligibleAccounts());
        model.addAttribute("account", account);
        model.addAttribute("name", name);
        model.addAttribute("target", target);
        model.addAttribute("date", date);
        model.addAttribute("share", share);
        return "goals";
    }

    private String form(Model model, SavingsGoal goal, String name, String target, String date, String share) {
        Account account = accounts.get(goal.accountId());
        AccountGoals standings = goals.ofAccount(account);
        model.addAttribute("goal", goal);
        GoalViews.Block block = blocks.block(standings);
        model.addAttribute("block", block);
        model.addAttribute("row", java.util.stream.Stream.concat(block.open().stream(), block.reached().stream())
                .filter(r -> r.id() == goal.id()).findFirst().orElseThrow());
        model.addAttribute("accountName", account.name());
        model.addAttribute("name", name);
        model.addAttribute("target", target);
        model.addAttribute("date", date);
        model.addAttribute("share", share);
        model.addAttribute("open", goal.isOpen());
        model.addAttribute("paused", goal.status() == SavingsGoal.Status.PAUSED);
        return "goal-form";
    }

    // ----- helpers

    private String change(long id, Model model, HttpServletResponse response, Runnable action) {
        SavingsGoal goal = found(id);
        try {
            action.run();
            return "redirect:/goals";
        } catch (SavingsGoalException e) {
            return refused(response, model, e, form(model, goal, goal.name(), plain(goal.target()),
                    goal.targetDate() == null ? "" : goal.targetDate().toString(), goal.share() == null ? "" : plain(goal.share())));
        }
    }

    private long accountId(String account) {
        try {
            return Long.parseLong(account.strip());
        } catch (NumberFormatException e) {
            throw new SavingsGoalException(SavingsGoalException.Reason.NOT_FOUND);
        }
    }

    private SavingsGoal found(long id) {
        return goals.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** The same, and the field of {@code form} the reason belongs to (issue #651), so the page marks it and the box on top links to it. */
    private static String refused(HttpServletResponse response, Model model, RuntimeException e, String view, String form) {
        model.addAttribute("errorField", FieldErrors.field(form, errorKey(e)));
        return refused(response, model, e, view);
    }

    private static String refused(HttpServletResponse response, Model model, RuntimeException e, String view) {
        model.addAttribute("error", errorKey(e));
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return view;
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof SavingsGoalException goal) {
            return "error.goal." + goal.reason().name().toLowerCase(Locale.ROOT);
        }
        if (e instanceof AmountFormatException amount) {
            return "error.amount." + amount.reason().name().toLowerCase(Locale.ROOT);
        }
        if (e instanceof AccountException account) {
            return "error.account." + account.reason().name().toLowerCase(Locale.ROOT);
        }
        throw e;
    }

    private static String plain(Money money) {
        return AccountsController.plainAmount(money);
    }
}
