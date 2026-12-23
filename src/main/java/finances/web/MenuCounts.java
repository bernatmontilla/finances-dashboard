package finances.web;

import finances.accounts.TransactionService;
import finances.settings.OptionalPages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * What the menu of every page shows besides its fixed links: the number of rows waiting in the review inbox (issue #303) and which saving and budget pages are in it. The menu fragment
 * reads it as {@code @menu.inboxCount()}, so the query runs only when a page with the menu is rendered, not for the health endpoint, a POST or a
 * download, and a failing query leaves the menu without a count instead of breaking the page (the error page included).
 */
@Component("menu")
public class MenuCounts {

    private static final Logger LOG = LoggerFactory.getLogger(MenuCounts.class);

    private final TransactionService transactions;

    private final OptionalPages pages;

    MenuCounts(TransactionService transactions, OptionalPages pages) {
        this.transactions = transactions;
        this.pages = pages;
    }

    /** Which saving and budget pages have a link (issue #846); all of them when it could not be read, so a page never loses its links by a failure. */
    public OptionalPages.Shown pages() {
        try {
            return pages.shown();
        } catch (DataAccessException e) {
            LOG.warn("The menu could not read which pages are in use ({}).", e.getClass().getSimpleName());
            return OptionalPages.Shown.ALL;
        }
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
