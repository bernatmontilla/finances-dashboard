package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import finances.accounts.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The inbox count of the menu (issue #303): the service's number, and nothing (not a failure) when it cannot be read. */
class MenuCountsTest {

    @Test
    void returnsTheCountOfTheReviewInbox() {
        TransactionService transactions = mock(TransactionService.class);
        when(transactions.reviewInboxCount()).thenReturn(3L);

        assertThat(new MenuCounts(transactions).inboxCount()).isEqualTo(3L);
    }

    @Test
    void returnsNullInsteadOfFailingWhenTheDatabaseCannotBeRead() {
        TransactionService transactions = mock(TransactionService.class);
        when(transactions.reviewInboxCount()).thenThrow(new DataAccessResourceFailureException("down"));

        assertThat(new MenuCounts(transactions).inboxCount()).isNull();
    }
}
