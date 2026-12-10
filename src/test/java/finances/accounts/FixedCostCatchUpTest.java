package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

/** The fixed-cost catch-up after a restore or an undo (issue #274): its steps, their order and that one failing never stops the next. Fictional data only. */
class FixedCostCatchUpTest {

    private FixedCostService fixedCosts;
    private FixedCostProposalService proposals;
    private IncomeProposalService incomeProposals;
    private FixedCostCatchUp catchUp;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void open() {
        fixedCosts = mock(FixedCostService.class);
        proposals = mock(FixedCostProposalService.class);
        incomeProposals = mock(IncomeProposalService.class);
        catchUp = new FixedCostCatchUp(fixedCosts, proposals, incomeProposals);
        logger = (Logger) LoggerFactory.getLogger(FixedCostCatchUp.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void close() {
        logger.detachAppender(appender);
    }

    @Test
    void matchingRunsBeforeProposingAndNothingIsLoggedWhenBothWork() {
        catchUp.afterChange();

        InOrder order = inOrder(fixedCosts, proposals, incomeProposals);
        order.verify(fixedCosts).matchPayments();
        order.verify(proposals).detect();
        order.verify(incomeProposals).detect();
        assertThat(appender.list).isEmpty();
    }

    @Test
    void aFailingMatchStillLetsProposingRunAndLogsOnlyTheExceptionClass() {
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(fixedCosts).matchPayments();

        catchUp.afterChange();

        verify(proposals).detect();
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Matching fixed costs failed: IllegalStateException");
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
    }

    @Test
    void aFailingProposalIsLoggedByItsClassOnly() {
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(proposals).detect();

        catchUp.afterChange();

        verify(fixedCosts).matchPayments();
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Proposing fixed costs failed: IllegalStateException");
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
    }

    @Test
    void aFailingFixedCostProposalStillLetsIncomeProposalsRun() {
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(proposals).detect();

        catchUp.afterChange();

        verify(incomeProposals).detect();
    }

    @Test
    void aFailingIncomeProposalIsLoggedByItsClassOnly() {
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Client BV")).when(incomeProposals).detect();

        catchUp.afterChange();

        verify(fixedCosts).matchPayments();
        verify(proposals).detect();
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Proposing income sources failed: IllegalStateException");
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
    }
}
