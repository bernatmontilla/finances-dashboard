package finances.sync;

import finances.accounts.FixedCostCatchUp;
import finances.categories.CategoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * What the application catches up once at start-up (issue #378), on one thread of its own so the pages are never delayed: the clean
 * fields, transfers and category rules ({@link CategoryService#startUpPass()}), then fixed-cost matching and proposals
 * ({@link FixedCostCatchUp#afterChange()}). A command-line restore happens while the service is stopped, so nothing else would catch up
 * the fixed costs until the next sync or import. The order matters: proposals read the transfer flags and clean counterparties, so they
 * must come after the first pass, never beside it. Both fixed-cost steps only add (hard rule 10).
 */
@Component
class StartUpCatchUp {

    private static final Logger LOG = LoggerFactory.getLogger(StartUpCatchUp.class);

    /** The name the page tests join before they set their rows up. */
    static final String THREAD_NAME = "categorise-transactions";

    private final CategoryService categories;
    private final FixedCostCatchUp fixedCosts;

    @Autowired
    StartUpCatchUp(CategoryService categories, FixedCostCatchUp fixedCosts) {
        this.categories = categories;
        this.fixedCosts = fixedCosts;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        Thread thread = new Thread(this::runOnce, THREAD_NAME);
        thread.setDaemon(true);
        thread.start();
    }

    /** The whole pass, in order; a failing first part never stops the fixed-cost steps. Only the exception class is logged (hard rule 11). */
    void runOnce() {
        try {
            categories.startUpPass();
        } catch (RuntimeException e) {
            LOG.warn("The start-up pass failed: {}", e.getClass().getSimpleName());
        }
        try {
            fixedCosts.afterChange();
        } catch (RuntimeException e) {
            LOG.warn("The start-up fixed-cost catch-up failed: {}", e.getClass().getSimpleName());
        }
    }
}
