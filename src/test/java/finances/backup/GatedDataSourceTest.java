package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.data.VisitMemory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Connections are kept open and used again, without one use leaving anything behind for the next, and never across a restore. */
class GatedDataSourceTest {

    @TempDir
    Path folder;

    private final DatabaseGate gate = new DatabaseGate();
    private final List<Connection> opened = new ArrayList<>();
    private GatedDataSource source;

    @BeforeEach
    void open() throws Exception {
        Files.createFile(folder.resolve("finances.db")); // or the second use would find another file than the first
        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.enforceForeignKeys(true);
        SQLiteDataSource sqlite = new SQLiteDataSource(config);
        sqlite.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        source = new GatedDataSource(new DelegatingDataSource(sqlite) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection connection = super.getConnection();
                opened.add(connection);
                return connection;
            }
        }, gate, folder.resolve("finances.db"));
        run("create table item (id integer primary key, name text)");
        run("insert into item (name) values ('first')");
    }

    @AfterEach
    void close() throws SQLException {
        source.close();
    }

    @Test
    void oneAfterTheOtherUsesTheSameOpenConnection() throws SQLException {
        for (int i = 0; i < 50; i++) {
            assertThat(count()).isEqualTo(1);
        }
        assertThat(opened).hasSize(1);
    }

    @Test
    void connectionsInUseAtTheSameTimeAreDifferentAndOnlyAFewStayOpen() throws SQLException {
        List<Connection> together = new ArrayList<>();
        for (int i = 0; i < GatedDataSource.KEPT_OPEN + 3; i++) {
            together.add(source.getConnection());
        }
        assertThat(opened).hasSize(GatedDataSource.KEPT_OPEN + 3).doesNotHaveDuplicates();
        for (Connection connection : together) {
            connection.close();
        }
        assertThat(stillOpen()).isEqualTo(GatedDataSource.KEPT_OPEN);
    }

    @Test
    void aTransactionThatWasNotFinishedIsUndoneAndTheNextUseCommitsByItself() throws SQLException {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("insert into item (name) values ('left halfway')");
        }
        try (Connection connection = source.getConnection()) {
            assertThat(connection.getAutoCommit()).isTrue();
        }
        assertThat(count()).isEqualTo(1);
        run("insert into item (name) values ('second')");
        assertThat(count()).isEqualTo(2);
        assertThat(opened).hasSize(1);
    }

    @Test
    void aStatementLeftOpenIsClosedWithTheConnectionSoItsReadEnds() throws SQLException {
        run("insert into item (name) values ('second')");
        Statement left;
        ResultSet rows;
        try (Connection connection = source.getConnection()) {
            left = connection.createStatement();
            rows = left.executeQuery("select id from item");
            assertThat(rows.next()).isTrue();
        }
        assertThat(left.isClosed()).isTrue();
        // A read that was still going on would hold the checkpoint back: busy (the first column) would be 1.
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("pragma wal_checkpoint(truncate)")) {
            assertThat(result.getInt(1)).isZero();
        }
    }

    @Test
    void aConnectionThatWasClosedCannotBeUsedAgainByItsOldHolder() throws SQLException {
        Connection old = source.getConnection();
        old.close();
        try (Connection next = source.getConnection()) {
            assertThat(old.isClosed()).isTrue();
            assertThat(next.isClosed()).isFalse();
            assertThatThrownBy(old::createStatement).isInstanceOf(SQLException.class);
            old.close(); // a second close does not take it away from the next holder
            try (Statement statement = next.createStatement()) {
                assertThat(statement.executeQuery("select count(*) from item").getInt(1)).isEqualTo(1);
            }
        }
    }

    @Test
    void aRestoreFindsNoConnectionOpenAndTheNextOneReadsTheNewFile() throws Exception {
        assertThat(count()).isEqualTo(1);
        Path database = folder.resolve("finances.db");
        gate.exclusive(Duration.ofSeconds(1), () -> {
            assertThat(stillOpen()).isZero();
            Files.move(database, folder.resolve("aside.db"));
            SQLiteDataSource other = new SQLiteDataSource();
            other.setUrl("jdbc:sqlite:" + database);
            try (Connection connection = other.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("create table item (id integer primary key, name text)");
            }
            return null;
        });
        assertThat(count()).isZero();
    }

    /** Somebody moves the file by hand: nothing may be read from or written to the old one any more, as when every use opened it anew. */
    @Test
    void aFileThatIsReplacedWhileTheApplicationRunsIsNoticedByTheNextUse() throws Exception {
        assertThat(count()).isEqualTo(1);
        Connection inUse = source.getConnection();
        Files.move(folder.resolve("finances.db"), folder.resolve("aside.db"));
        assertThatThrownBy(this::count).isInstanceOf(SQLException.class).hasMessageContaining("no such table");
        inUse.close(); // it still has the old file open, so it is not kept
        assertThatThrownBy(this::count).isInstanceOf(SQLException.class).hasMessageContaining("no such table");
        run("create table item (id integer primary key, name text)");
        assertThat(count()).isZero();
    }

    @Test
    void closingTheSourceClosesWhatItKeptAndKeepsNothingAfterwards() throws SQLException {
        Connection inUse = source.getConnection();
        assertThat(count()).isEqualTo(1);
        source.close();
        assertThat(stillOpen()).isEqualTo(1);
        inUse.close();
        assertThat(stillOpen()).isZero();
        assertThat(folder.resolve("finances.db-wal")).doesNotExist();
    }

    @Test
    void aReadLeavesTheMemoryOfAVisitOnAndAWriteEndsIt() throws SQLException {
        VisitMemory.begin();
        try {
            try (Connection connection = source.getConnection(); PreparedStatement read = connection.prepareStatement("select name from item")) {
                read.executeQuery();
            }
            assertThat(VisitMemory.isOn()).isTrue();
            try (Connection connection = source.getConnection();
                    PreparedStatement write = connection.prepareStatement("update item set name = 'other'")) {
                assertThat(VisitMemory.isOn()).as("off before it runs").isFalse();
                write.executeUpdate();
            }
            VisitMemory.begin();
            run("delete from item");
            assertThat(VisitMemory.isOn()).as("a statement whose text comes later").isFalse();
        } finally {
            VisitMemory.end();
        }
    }

    private long stillOpen() throws SQLException {
        long open = 0;
        for (Connection connection : opened) {
            open += connection.isClosed() ? 0 : 1;
        }
        return open;
    }

    private void run(String sql) throws SQLException {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private int count() throws SQLException {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("select count(*) from item")) {
            return result.getInt(1);
        }
    }
}
