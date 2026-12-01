package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The catch-up after a restore or an undo (issue #145): its steps, their order and that one failing never stops the next. Fictional data only. */
class CategoryCatchUpTest {

    private CleaningService cleaning;
    private TransferService transfers;
    private CategoryService categories;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        cleaning = mock(CleaningService.class);
        transfers = mock(TransferService.class);
        categories = spy(new CategoryService(JdbcClient.create(dataSource), Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC),
                new DataSourceTransactionManager(dataSource), cleaning, transfers));
    }

    @Test
    void theStepsRunInTheOrderOfTheStartUpPass() {
        categories.catchUpAfterChange();

        InOrder order = inOrder(cleaning, transfers, categories);
        order.verify(cleaning).rederive();
        order.verify(transfers).recogniseAfterChange();
        order.verify(categories).categoriseNew();
    }

    @Test
    void aFailingStepNeverStopsTheNextAndLogsOnlyTheExceptionClass() {
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL51XMPL0000000001 12.34")).when(cleaning).rederive();

            categories.catchUpAfterChange();

            verify(transfers).recogniseAfterChange();
            verify(categories).categoriseNew();
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Deriving clean transaction fields failed: IllegalStateException");
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void aFailingCategorisationIsLoggedByItsClassOnly() {
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("Corner Grocery 100.00")).when(categories).categoriseNew();

            categories.catchUpAfterChange();

            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Categorising transactions failed: IllegalStateException");
        } finally {
            logger.detachAppender(appender);
        }
    }
}
