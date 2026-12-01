package finances.data;

import java.io.IOException;
import java.util.Arrays;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The newest database version, read from the migration files on the classpath, so a test that checks "ends at the newest version" does not
 * hard-code a number that the next migration changes.
 */
public final class NewestMigration {

    private NewestMigration() {
    }

    /** The highest {@code V<n>__...sql} version in {@code db/migration}. */
    public static int version() {
        try {
            return Arrays.stream(new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql"))
                    .map(resource -> resource.getFilename())
                    .mapToInt(name -> Integer.parseInt(name.substring(1, name.indexOf("__"))))
                    .max().orElseThrow(() -> new IllegalStateException("no migration on the classpath"));
        } catch (IOException e) {
            throw new IllegalStateException("cannot list the migrations", e);
        }
    }
}
