package finances.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.FinancesApplication;
import finances.sync.SyncNowCheck;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/** The clean-up of a test's data folder (issue #735): the context is closed first, and nothing is swallowed. */
class TemporaryDataFolderTest {

    private static ConfigurableApplicationContext start(Path folder) {
        return SpringApplication.run(FinancesApplication.class, "--finances.data-dir=" + folder, "--finances.sync.enabled=false", "--server.port=0");
    }

    @Test
    void closesTheApplicationBeforeItRemovesTheFolderWhileSqliteHoldsItsFiles() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        ConfigurableApplicationContext context = start(folder);
        try {
            try (Connection connection = context.getBean(DataSource.class).getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("create table helper_probe (id integer)");
                statement.execute("insert into helper_probe (id) values (1)");
                // SQLite keeps these two files while a connection is open: the files the clean-up used to race with.
                assertThat(folder.resolve("finances.db-wal")).exists();
                assertThat(folder.resolve("finances.db-shm")).exists();
            }
        } finally {
            TemporaryDataFolder.closeThenDelete(context, folder);
        }

        assertThat(folder).doesNotExist();
        assertThat(context.isActive()).isFalse();
    }

    @Test
    void aClosedContextStillHasItsFolderDeleted() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        ConfigurableApplicationContext context = start(folder);
        context.close();

        TemporaryDataFolder.closeThenDelete(context, folder);

        assertThat(folder).doesNotExist();
    }

    @Test
    void deleteRemovesANestedFolderCompletely() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        Files.writeString(folder.resolve("top.txt"), "a");
        Files.createDirectories(folder.resolve("sub"));
        Files.writeString(folder.resolve("sub").resolve("inner.txt"), "b");

        TemporaryDataFolder.delete(folder);

        assertThat(folder).doesNotExist();
    }

    @Test
    void deleteOfAFolderThatIsNotThereIsNotAnError() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        Files.delete(folder);

        TemporaryDataFolder.delete(folder);

        assertThat(folder).doesNotExist();
    }

    @Test
    void aDeleteThatCannotCompleteIsNotSwallowed() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        Path sub = Files.createDirectories(folder.resolve("sub"));
        Files.writeString(sub.resolve("inner.txt"), "b");
        try {
            Assumptions.assumeTrue(Files.getFileStore(sub).supportsFileAttributeView("posix") && !"root".equals(System.getProperty("user.name")));
            Files.setPosixFilePermissions(sub, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));

            assertThatThrownBy(() -> TemporaryDataFolder.delete(folder)).isInstanceOf(IOException.class);
        } finally {
            Files.setPosixFilePermissions(sub, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
            TemporaryDataFolder.delete(folder);
        }
    }

    @Test
    void aFolderWhoseDatabaseIsStillOpenIsNotDeletedAndTheMessageSaysWhy() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        ConfigurableApplicationContext context = start(folder);
        Connection stillOpen = null;
        try {
            // A connection that the closed context does not own: what a thread of the application that outlives the context holds (#796).
            stillOpen = context.getBean(DataSource.class).getConnection();
            try (Statement statement = stillOpen.createStatement()) {
                statement.execute("select count(*) from sqlite_master");
            }
            context.close();

            assertThatThrownBy(() -> TemporaryDataFolder.delete(folder)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("connection to the database is still open");
            assertThat(folder.resolve("finances.db")).as("nothing was deleted").exists();
        } finally {
            if (stillOpen != null) {
                stillOpen.close();
            }
            TemporaryDataFolder.delete(folder);
        }
        assertThat(folder).doesNotExist();
    }

    @Test
    void afterTheContextIsClosedNoThreadOfTheApplicationIsLeftAndTheFolderGoes() throws Exception {
        Path folder = TemporaryDataFolder.create("finances-test-folder-helper");
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        ConfigurableApplicationContext context = start(folder);
        // The thread that checks for data problems after a bank link, and the one that fetches after Sync now: both read the database.
        context.getBean(SyncNowCheck.class).afterLinkSync();
        context.getBean(SyncNowCheck.class).afterSyncNow();

        TemporaryDataFolder.closeThenDelete(context, folder);

        Set<String> leftOver = Thread.getAllStackTraces().keySet().stream().filter(thread -> !before.contains(thread) && thread.isAlive())
                .map(Thread::getName).filter(name -> name.endsWith("-fetch") || name.equals("sync-now-check") || name.equals("bank-sync")
                        || name.equals("weekly-digest"))
                .collect(java.util.stream.Collectors.toSet());
        assertThat(leftOver).as("threads of the closed application").isEmpty();
        assertThat(folder).doesNotExist();
    }
}
