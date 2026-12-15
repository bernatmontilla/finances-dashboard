package finances.web;

import finances.accounts.AccountService;
import finances.accounts.OwnIban;
import finances.accounts.OwnIbanException;
import finances.accounts.OwnIbanService;
import finances.accounts.Scope;
import finances.accounts.TransferException;
import finances.accounts.TransferProposal;
import finances.accounts.TransferService;
import finances.categories.CategoryService;
import java.util.List;
import java.util.Locale;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * Proposed transfers (issue #148): two transactions that look like the two sides of a move between own accounts with no IBAN to say so. A GET
 * never writes; the owner's answers (pair, not a pair, propose again) are written by {@link TransferService}.
 */
@Controller
class TransfersController {

    private static final String PATH = "/transfers/proposals";

    private static final String OWN_IBANS = "/transfers/own-ibans";

    /** How many blocking rows a refusal lists (as the account form does, issue #531). */
    private static final int BLOCK_ROWS = 20;

    private final TransferService transfers;
    private final OwnIbanService ownIbans;
    private final CategoryService categories;
    private final ToDoTabs toDoTabs;
    private final AccountService accounts;

    TransfersController(TransferService transfers, OwnIbanService ownIbans, CategoryService categories, ToDoTabs toDoTabs, AccountService accounts) {
        this.accounts = accounts;
        this.toDoTabs = toDoTabs;
        this.transfers = transfers;
        this.ownIbans = ownIbans;
        this.categories = categories;
    }

    /** An entry of the list of own IBANs as the page shows it (issue #149). */
    record OwnIbanView(long id, String iban, String name, String scope, boolean isAccount) {
    }

    @GetMapping(OWN_IBANS)
    String ownIbans(Model model) {
        return showOwnIbans(model, null, "", "", "private");
    }

    @PostMapping(OWN_IBANS)
    String addOwnIban(@RequestParam(defaultValue = "") String iban, @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "private") String scope, Model model) {
        try {
            ownIbans.add(iban, name, Scope.valueOf(scope.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return showOwnIbans(model, "error.ownIban.scope", iban, name, "private");
        } catch (OwnIbanException e) {
            return showOwnIbans(model, ownIbanError(e), iban, name, scope);
        }
        return "redirect:" + OWN_IBANS;
    }

    @GetMapping(OWN_IBANS + "/{id}/edit")
    String editOwnIban(@PathVariable long id, Model model) {
        OwnIban entry = ownIbans.list().stream().filter(e -> e.id() == id).findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return showOwnIbanEdit(model, entry, null, entry.name(), entry.scope().code());
    }

    @PostMapping(OWN_IBANS + "/{id}")
    String changeOwnIban(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "private") String scope,
            Model model, HttpServletResponse response) {
        OwnIban entry = ownIbans.list().stream().filter(e -> e.id() == id).findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        try {
            Scope newScope = Scope.valueOf(scope.strip().toUpperCase(Locale.ROOT));
            categories.saveUnlessItFreesChoices(BLOCK_ROWS, () -> ownIbans.update(id, name, newScope));
        } catch (IllegalArgumentException e) {
            return showOwnIbanEdit(model, entry, "error.ownIban.scope", name, entry.scope().code());
        } catch (CategoryService.ScopeChangeRefused e) {
            addBlock(model, e.choices());
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return showOwnIbanEdit(model, entry, null, name, scope);
        } catch (OwnIbanException e) {
            return showOwnIbanEdit(model, entry, ownIbanError(e), name, scope);
        }
        return "redirect:" + OWN_IBANS;
    }

    private String showOwnIbanEdit(Model model, OwnIban entry, String error, String name, String scope) {
        model.addAttribute("entry", new OwnIbanView(entry.id(), entry.iban(), entry.name(), entry.scope().code(), entry.isAccount()));
        model.addAttribute("scopes", java.util.Arrays.stream(Scope.values()).map(Scope::code).toList());
        model.addAttribute("name", name);
        model.addAttribute("scope", scope);
        model.addAttribute("error", error);
        model.addAttribute("errorField", FieldErrors.field(error));
        return "own-iban-edit";
    }

    @PostMapping(OWN_IBANS + "/{id}/remove")
    String removeOwnIban(@PathVariable long id, Model model, HttpServletResponse response) {
        try {
            categories.saveUnlessItFreesChoices(BLOCK_ROWS, () -> {
                ownIbans.remove(id);
                return null;
            });
        } catch (CategoryService.ScopeChangeRefused e) {
            // Removing the entry would give rows back to the spending of their account under a category of the other scope (issue #603): nothing was
            // removed. The list again, with the rows to put right first.
            addBlock(model, e.choices());
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return showOwnIbans(model, null, "", "", "private");
        } catch (OwnIbanException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return "redirect:" + OWN_IBANS;
    }

    private void addBlock(Model model, CategoryService.OutOfScopeChoices choices) {
        model.addAttribute("ownIbanBlock", choices);
        model.addAttribute("ownIbanBlockRows", CategoryViews.outOfScope(choices.rows(), accounts.today()));
        model.addAttribute("ownIbanBlockMore", Math.max(0, choices.total() - choices.rows().size()));
    }

    private static String ownIbanError(OwnIbanException e) {
        return switch (e.reason()) {
            case IBAN_INVALID -> "error.ownIban.invalid";
            case IBAN_TAKEN -> "error.ownIban.taken";
            case ACCOUNT_IBAN -> "error.ownIban.account";
            case NAME_EMPTY -> "error.ownIban.name";
            case NAME_TOO_LONG -> "error.ownIban.nameLong";
            case SCOPE_INVALID -> "error.ownIban.scope";
            case NOT_FOUND -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
    }

    private String showOwnIbans(Model model, String error, String iban, String name, String scope) {
        List<OwnIbanView> entries = ownIbans.list().stream().map(e -> new OwnIbanView(e.id(), e.iban(), e.name(), e.scope().code(), e.isAccount())).toList();
        model.addAttribute("entries", entries);
        model.addAttribute("scopes", java.util.Arrays.stream(Scope.values()).map(Scope::code).toList());
        model.addAttribute("iban", iban);
        model.addAttribute("name", name);
        model.addAttribute("scope", scope);
        model.addAttribute("error", error);
        model.addAttribute("errorField", FieldErrors.field(error));
        return "own-ibans";
    }

    /** A proposed or rejected pair as the page shows it. */
    record ProposalView(long outId, long inId, String outAccount, String inAccount, String outDate, String inDate, String amount, List<Why> why) {
    }

    /** One sentence of "why this pair": the message key of the evidence and the account name it says (issue #611). */
    record Why(String key, String account) {
    }

    /** A proposal as a page shows it; the To do tab (issue #743) draws the same cards from it. */
    static ProposalView view(TransferProposal p) {
        return new ProposalView(p.outId(), p.inId(), p.outAccountName(), p.inAccountName(), DateText.longDate(p.outDate()), DateText.longDate(p.inDate()),
                p.amount().format(), why(p));
    }

    /**
     * The reasons of a proposal, one sentence per side that says something, or the single "only amount and dates" sentence when neither does. A
     * rejected pair has none. The name of an account is on the page already; an IBAN never is.
     */
    private static List<Why> why(TransferProposal p) {
        TransferProposal.Basis basis = p.basis();
        if (basis == null) {
            return List.of();
        }
        List<Why> found = new java.util.ArrayList<>();
        side(found, "out", basis.out(), p.inAccountName());
        side(found, "in", basis.in(), p.outAccountName());
        return found.isEmpty() ? List.of(new Why("transfers.proposals.why.nothing", "")) : found;
    }

    private static void side(List<Why> found, String side, TransferProposal.Evidence evidence, String otherAccount) {
        switch (evidence) {
            case NAME -> found.add(new Why("transfers.proposals.why." + side + ".name", otherAccount));
            case IBAN -> found.add(new Why("transfers.proposals.why." + side + ".iban", otherAccount));
            case NOTHING -> {
            }
        }
    }

    @GetMapping(PATH)
    String proposals(Model model) {
        return show(model, null);
    }

    @PostMapping(PATH + "/pair")
    String pair(@RequestParam long out, @RequestParam("in") long in, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(model, response, from, () -> transfers.pairProposal(out, in));
    }

    @PostMapping(PATH + "/reject")
    String reject(@RequestParam long out, @RequestParam("in") long in, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(model, response, from, () -> transfers.rejectProposal(out, in));
    }

    @PostMapping("/transfers/rejections/undo")
    String undo(@RequestParam long out, @RequestParam("in") long in, Model model, HttpServletResponse response) {
        return act(model, response, "", () -> transfers.undoRejection(out, in));
    }

    /**
     * Runs one answer. A card of the To do tab posts {@code from=todo} (issue #743): the answer comes back to that tab, and a refusal is shown
     * on that tab with status 400 (issue #760); on this page a refusal is shown here, as it always was, and any other value changes nothing.
     */
    private String act(Model model, HttpServletResponse response, String from, Runnable action) {
        try {
            action.run();
        } catch (TransferException e) {
            if (e.reason() == TransferException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            String error = switch (e.reason()) {
                case NOT_BOOKED -> "error.transfer.not_booked";
                case BOOKKEEPING -> "error.transfer.bookkeeping";
                case SAME_ACCOUNT -> "error.transfer.same_account";
                case IN_PAIR -> "error.transfer.in_pair";
                default -> "error.transfer.not_a_candidate";
            };
            if ("todo".equals(from)) {
                // Issue #760: a card of the To do tab is refused on that tab, drawn from what is open now.
                response.setStatus(HttpStatus.BAD_REQUEST.value());
                return toDoTabs.transfers(model, error);
            }
            return show(model, error);
        }
        return "todo".equals(from) ? "redirect:/review/transfers" : "redirect:" + PATH;
    }

    private String show(Model model, String error) {
        List<ProposalView> found = transfers.proposals().stream().map(TransfersController::view).toList();
        model.addAttribute("proposals", found);
        model.addAttribute("rejections", transfers.rejections().stream().map(TransfersController::view).toList());
        model.addAttribute("error", error);
        return "transfer-proposals";
    }
}
