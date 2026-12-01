package finances.web;

import finances.accounts.TransferException;
import finances.accounts.TransferProposal;
import finances.accounts.TransferService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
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

    private final TransferService transfers;

    TransfersController(TransferService transfers) {
        this.transfers = transfers;
    }

    /** A proposed or rejected pair as the page shows it. */
    record ProposalView(long outId, long inId, String outAccount, String inAccount, String outDate, String inDate, String amount) {
    }

    private static ProposalView view(TransferProposal p) {
        return new ProposalView(p.outId(), p.inId(), p.outAccountName(), p.inAccountName(), p.outDate().toString(), p.inDate().toString(),
                p.amount().format());
    }

    @GetMapping(PATH)
    String proposals(Model model) {
        return show(model, null);
    }

    @PostMapping(PATH + "/pair")
    String pair(@RequestParam long out, @RequestParam("in") long in, Model model) {
        return act(model, () -> transfers.pairByHand(out, in));
    }

    @PostMapping(PATH + "/reject")
    String reject(@RequestParam long out, @RequestParam("in") long in, Model model) {
        return act(model, () -> transfers.rejectProposal(out, in));
    }

    @PostMapping("/transfers/rejections/undo")
    String undo(@RequestParam long out, @RequestParam("in") long in, Model model) {
        return act(model, () -> transfers.undoRejection(out, in));
    }

    private String act(Model model, Runnable action) {
        try {
            action.run();
        } catch (TransferException e) {
            if (e.reason() == TransferException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return show(model, switch (e.reason()) {
                case NOT_BOOKED -> "error.transfer.not_booked";
                case BOOKKEEPING -> "error.transfer.bookkeeping";
                case SAME_ACCOUNT -> "error.transfer.same_account";
                case IN_PAIR -> "error.transfer.in_pair";
                default -> "error.transfer.not_a_candidate";
            });
        }
        return "redirect:" + PATH;
    }

    private String show(Model model, String error) {
        List<ProposalView> found = transfers.proposals().stream().map(TransfersController::view).toList();
        model.addAttribute("proposals", found);
        model.addAttribute("rejections", transfers.rejections().stream().map(TransfersController::view).toList());
        model.addAttribute("error", error);
        return "transfer-proposals";
    }
}
