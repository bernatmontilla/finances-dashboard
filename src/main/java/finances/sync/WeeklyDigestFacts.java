package finances.sync;

import finances.accounts.FixedCostProposalService;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import org.springframework.stereotype.Component;

/**
 * The counts of {@link WeeklyDigestNotifier} read from the services the pages use (issue #322): the inbox count is the one the review inbox shows,
 * so it uses the inbox start date; the proposals are counted as the transfers and fixed-costs pages show them. Read only; nothing here logs.
 */
@Component
class WeeklyDigestFacts implements WeeklyDigestNotifier.Facts {

    private final TransactionService transactions;
    private final TransferService transfers;
    private final FixedCostProposalService fixedCostProposals;

    WeeklyDigestFacts(TransactionService transactions, TransferService transfers, FixedCostProposalService fixedCostProposals) {
        this.transactions = transactions;
        this.transfers = transfers;
        this.fixedCostProposals = fixedCostProposals;
    }

    @Override
    public WeeklyDigestNotifier.Counts counts() {
        return new WeeklyDigestNotifier.Counts(transactions.reviewInboxCount(), transfers.proposalCount(), fixedCostProposals.proposals().size());
    }
}
