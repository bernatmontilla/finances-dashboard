package finances.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import finances.data.DataFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The key of the assistant: shown once, stored as a hash, and gone when the access is switched off. */
class AssistantAccessTest {

    @TempDir
    Path folder;
    private AssistantAccess access;
    private Path file;

    @BeforeEach
    void open() {
        access = new AssistantAccess(DataFolder.open(folder.toString()));
        file = folder.resolve("secrets").resolve("assistant-access");
    }

    @Test
    void theAccessIsOffUntilAKeyIsMade() {
        assertThat(access.level()).isEmpty();
        assertThat(access.since()).isEmpty();
        assertThat(access.levelOf("anything")).isEmpty();
        assertThat(access.change(AssistantAccess.Level.EDIT)).isFalse();
        assertThat(file).doesNotExist();
    }

    @Test
    void onlyTheNewestKeyWorksAndTheFileDoesNotHoldIt() throws IOException {
        String first = access.makeKey(AssistantAccess.Level.EDIT);
        String second = access.makeKey(AssistantAccess.Level.READ);

        assertThat(second).matches("fdk_[A-Za-z0-9_-]{43}").isNotEqualTo(first);
        assertThat(access.levelOf(first)).isEmpty();
        assertThat(access.levelOf(null)).isEmpty();
        assertThat(access.levelOf(second + "x")).isEmpty();
        assertThat(access.levelOf(second)).contains(AssistantAccess.Level.READ);
        assertThat(Files.readString(file)).startsWith("read\n").doesNotContain(second).doesNotContain(second.substring(4));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
        try (var files = Files.list(file.getParent())) {
            assertThat(files).containsExactly(file);
        }
    }

    @Test
    void theLevelChangesUnderTheSameKeyAndSwitchingOffEndsIt() {
        String key = access.makeKey(AssistantAccess.Level.READ);
        assertThat(access.change(AssistantAccess.Level.EDIT)).isTrue();
        assertThat(access.levelOf(key)).contains(AssistantAccess.Level.EDIT);

        access.switchOff();
        access.switchOff();
        assertThat(access.levelOf(key)).isEmpty();
        assertThat(file).doesNotExist();
    }

    @Test
    void aFileThatSaysNothingUsableIsNoAccess() throws IOException {
        Files.createDirectories(file.getParent());
        for (String content : new String[] {"", "edit\n", "edit\n\n", "all\n" + "0".repeat(64) + "\n", "edit\nshort\n"}) {
            Files.writeString(file, content);
            assertThat(access.level()).as(content).isEmpty();
            assertThat(access.levelOf("")).as(content).isEmpty();
        }
    }
}
