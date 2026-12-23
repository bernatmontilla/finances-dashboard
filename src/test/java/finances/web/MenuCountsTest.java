package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import finances.accounts.TransactionService;
import finances.settings.OptionalPages;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The inbox count of the menu (issue #303): the service's number, and nothing (not a failure) when it cannot be read. */
class MenuCountsTest {

    @Test
    void returnsTheCountOfTheReviewInbox() {
        TransactionService transactions = mock(TransactionService.class);
        when(transactions.reviewInboxCount()).thenReturn(3L);

        assertThat(new MenuCounts(transactions, mock(OptionalPages.class)).inboxCount()).isEqualTo(3L);
    }

    @Test
    void returnsNullInsteadOfFailingWhenTheDatabaseCannotBeRead() {
        TransactionService transactions = mock(TransactionService.class);
        when(transactions.reviewInboxCount()).thenThrow(new DataAccessResourceFailureException("down"));

        assertThat(new MenuCounts(transactions, mock(OptionalPages.class)).inboxCount()).isNull();
    }

    @Test
    void everyPageKeepsItsLinkWhenWhatIsInUseCannotBeRead() {
        OptionalPages pages = mock(OptionalPages.class);
        when(pages.shown()).thenThrow(new DataAccessResourceFailureException("down"));

        assertThat(new MenuCounts(mock(TransactionService.class), pages).pages()).isEqualTo(OptionalPages.Shown.ALL);
    }
}
