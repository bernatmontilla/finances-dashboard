package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.FixedCostService;
import finances.accounts.ReservationService;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The page of all transactions across accounts, newest first, paged, with search and filters in the address (issue #84), and the page of
 * one transaction with its note. Everything is read in the database; the only thing written is the owner's note.
 */
@Controller
class TransactionsController {

    private static final String PATH = "/transactions";

    private final AccountService accounts;
    private final TransactionService transactions;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;

    TransactionsController(AccountService accounts, TransactionService transactions, ReservationService reservations,
            FixedCostService fixedCosts) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.reservations = reservations;
        this.fixedCosts = fixedCosts;
    }

    @GetMapping(PATH)
    String list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String direction,
            @RequestParam(defaultValue = "") String min, @RequestParam(defaultValue = "") String max,
            @RequestParam(defaultValue = "0") String page, Model model) {
        LocalDate today = accounts.today();
        TransactionViews.FilterForm form = new TransactionViews.FilterForm(q, account, scope, from, to, direction, min, max);
        TransactionViews.Parsed parsed = TransactionViews.parse(form);
        List<Account> everyAccount = new ArrayList<>(accounts.list(false).stream().map(AccountSummary::account).toList());
        everyAccount.addAll(accounts.list(true).stream().map(AccountSummary::account).toList());
        model.addAttribute("form", form);
        model.addAttribute("errors", parsed.errors());
        model.addAttribute("accountOptions", TransactionViews.accountOptions(everyAccount, form.account()));
        model.addAttribute("quick", TransactionViews.quickChoices(form, today));
        model.addAttribute("clearPath", PATH);
        model.addAttribute("filtersOpen", form.hasMore());
        if (parsed.valid()) {
            String accountName = everyAccount.stream().filter(a -> parsed.filter().accountId() != null && a.id() == parsed.filter().accountId())
                    .map(Account::name).findFirst().orElse(null);
            model.addAttribute("transactions", TransactionViews.page(transactions.search(parsed.filter(), TransactionViews.pageNumber(page)), PATH, form));
            model.addAttribute("totals", TransactionViews.totals(transactions.totals(parsed.filter())));
            model.addAttribute("summary", TransactionViews.summary(parsed.filter(), accountName));
        }
        model.addAttribute("groups", AccountViews.groups(accounts.list(false), today, transactions.lastDelivered(), transactions.zone(), accounts.latestBankBalances()));
        return "transactions";
    }

    @GetMapping(PATH + "/{id}")
    String one(@PathVariable long id, Model model) {
        showOne(id, model, null, null);
        return "transaction";
    }

    @PostMapping(PATH + "/{id}/note")
    String saveNote(@PathVariable long id, @RequestParam(defaultValue = "") String note, Model model) {
        try {
            transactions.setNote(id, note);
        } catch (TransactionException e) {
            if (e.reason() == TransactionException.Reason.NOTE_TOO_LONG) {
                showOne(id, model, "error.transaction.note_too_long", note);
                return "transaction";
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return "redirect:" + PATH + "/" + id;
    }

    private void showOne(long id, Model model, String error, String typedNote) {
        Transaction transaction;
        String raw;
        try {
            transaction = transactions.get(id);
            raw = transactions.raw(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        model.addAttribute("transaction", TransactionViews.detail(transaction, raw, reservations.closedAgainst(id),
                fixedCosts.matchOf(id).orElse(null), transactions.zone()));
        model.addAttribute("noteText", typedNote != null ? typedNote : transaction.note() == null ? "" : transaction.note());
        if (error != null) {
            model.addAttribute("error", error);
        }
    }
}
