package finances.web;

import finances.accounts.TransactionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * What the menu of every page shows besides its links (issue #303): the number of rows waiting in the review inbox. The menu fragment
 * reads it as {@code @menu.inboxCount()}, so the query runs only when a page with the menu is rendered, not for the health endpoint, a POST or a
 * download, and a failing query leaves the menu without a count instead of breaking the page (the error page included).
 */
@Component("menu")
public class MenuCounts {

    private static final Logger LOG = LoggerFactory.getLogger(MenuCounts.class);

    private final TransactionService transactions;

    MenuCounts(TransactionService transactions) {
        this.transactions = transactions;
    }

    /** The number of rows in the review inbox (the figure the overview shows), or null when it could not be read. */
    public Long inboxCount() {
        try {
            return transactions.reviewInboxCount();
        } catch (DataAccessException e) {
            LOG.warn("The menu could not read the review inbox count ({}).", e.getClass().getSimpleName());
            return null;
        }
    }
}
