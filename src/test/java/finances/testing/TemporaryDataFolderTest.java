package finances.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.FinancesApplication;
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
}
