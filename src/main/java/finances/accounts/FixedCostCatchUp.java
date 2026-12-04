package finances.accounts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Fixed-cost matching and proposals right after another database was swapped in by a restore or an undo (issue #274), the same moment
 * {@code CategoryService.catchUpAfterChange()} catches up the categories (issue #145). Since issue #378 it also runs once at start-up
 * (after a command-line restore, made while the service was stopped) and in the daily run when the bank sync stored nothing, so a new day
 * that opens a match window catches up without a sync. Without it a charge that the restored
 * transactions paid showed as still to come until the next sync or import.
 *
 * <p>The steps and their order are those of an import ({@code CsvImportService}): {@link FixedCostService#matchPayments()}, then
 * {@link FixedCostProposalService#detect()}. Both only add links and proposals: an owner's untick, skip, rejection or earlier link is
 * never touched, and reading the same data twice stores nothing twice (hard rule 10). The logger lives here because the backup code
 * must not log and {@link FixedCostService} logs nothing; only the exception class is logged (hard rule 11).
 */
@Service
public class FixedCostCatchUp {

    private static final Logger LOG = LoggerFactory.getLogger(FixedCostCatchUp.class);

    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;

    public FixedCostCatchUp(FixedCostService fixedCosts, FixedCostProposalService proposals) {
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
    }

    /** Matches the stored payments to the fixed costs, then proposes new ones. A failing step never fails the caller or the next step. */
    public void afterChange() {
        try {
            fixedCosts.matchPayments();
        } catch (RuntimeException e) {
            LOG.warn("Matching fixed costs failed: {}", e.getClass().getSimpleName());
        }
        try {
            proposals.detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing fixed costs failed: {}", e.getClass().getSimpleName());
        }
    }
}
