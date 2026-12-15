package finances.testing;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The temporary data folder of a test class that starts the application (issue #735). SQLite owns {@code finances.db-wal} and {@code finances.db-shm}
 * as long as the application context is open, and removes or rewrites them while a folder is being walked, so a folder is deleted only after the context
 * is closed, and then nothing that goes wrong is ignored: a file that is left over or disappears is a real fault.
 * <p>
 * A test class that starts the application with {@code @SpringBootTest} creates its folder with {@link #create}, keeps it in a {@code private static final Path DATA},
 * and carries {@code @ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)} <em>above</em> {@code @SpringBootTest} and {@code @DirtiesContext}. A test's own
 * {@code @AfterAll} runs while the context is still open, and Spring still asks for the context after it, so the folder cannot be removed there. The extension is
 * registered before Spring's, so its {@code afterAll} runs after Spring has closed the dirtied context.
 */
public final class TemporaryDataFolder {

    private TemporaryDataFolder() {
    }

    /** A new, empty folder under the system's temporary folder, named from {@code prefix}. */
    public static Path create(String prefix) {
        try {
            return Files.createTempDirectory(prefix);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Closes the context (and with it the SQLite connections), then deletes the folder. Closing a context that is already closed does nothing. For a test that starts the application itself. */
    public static void closeThenDelete(ApplicationContext context, Path folder) throws IOException {
        if (context instanceof ConfigurableApplicationContext configurable && configurable.isActive()) {
            configurable.close();
        }
        delete(folder);
    }

    /** Deletes the folder and everything in it; nothing is ignored except a folder that was never there. */
    public static void delete(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }
        requireTheDatabaseClosed(folder);
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * SQLite removes {@code finances.db-wal} and {@code finances.db-shm} when the last connection to the database closes. If one is still there, a
     * connection is open (a thread of the application that outlived its context, issue #796): the folder is refused with that said, instead of a walk
     * that fails or leaves files depending on the moment the connection closes. Not a retry and not a wait.
     */
    private static void requireTheDatabaseClosed(Path folder) {
        for (String name : new String[] { "finances.db-wal", "finances.db-shm" }) {
            if (Files.exists(folder.resolve(name))) {
                throw new IllegalStateException("A connection to the database is still open: " + name + " is still in the data folder. "
                        + "Something outlives the application context; the folder was not deleted.");
            }
        }
    }

    /** Deletes the {@code DATA} folder of the test class once the class is over and Spring has closed its context (see the class comment). */
    public static final class RemovedAfterTheContext implements BeforeAllCallback, AfterAllCallback {

        private static final String FIELD = "DATA";

        @Override
        public void beforeAll(ExtensionContext extension) {
            Class<?> testClass = extension.getRequiredTestClass();
            if (!AnnotatedElementUtils.hasAnnotation(testClass, DirtiesContext.class)) {
                throw new IllegalStateException(testClass.getName() + " removes its data folder after the context, so the context must be closed with the class: add @DirtiesContext");
            }
        }

        @Override
        public void afterAll(ExtensionContext extension) throws Exception {
            Class<?> testClass = extension.getRequiredTestClass();
            Field field = testClass.getDeclaredField(FIELD);
            field.setAccessible(true);
            Path folder = (Path) field.get(null);
            Path temporary = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
            if (!folder.toAbsolutePath().normalize().startsWith(temporary) || !folder.getFileName().toString().startsWith("finances-test")) {
                throw new IllegalStateException(testClass.getName() + "." + FIELD + " is not a folder made by TemporaryDataFolder.create: " + folder.getFileName());
            }
            delete(folder);
        }
    }
}
