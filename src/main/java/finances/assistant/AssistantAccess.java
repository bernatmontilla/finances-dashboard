package finances.assistant;

import finances.data.DataFolder;
import finances.outbound.ApplicationCredentials;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Whether an AI assistant may use the dashboard, how far, and with which key (docs/decisions/ai-assistant.md): the file {@code secrets/assistant-access} in the
 * data folder, the level on the first line and the SHA-256 of the key on the second. Without that file there is no access. The key itself is shown to the owner
 * once and stored nowhere, so whoever reads the file cannot use it; like every secret it is in no backup and never in a log. The file is read on every use.
 */
@Component
public class AssistantAccess {

    public static final String FILE = "assistant-access";
    /** Recognisable when it turns up where it should not be. */
    private static final String PREFIX = "fdk_";
    private static final int KEY_BYTES = 32;

    /** How far the access goes. */
    public enum Level {
        READ, EDIT;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Optional<Level> of(String code) {
            return Arrays.stream(values()).filter(level -> level.code().equals(code)).findFirst();
        }
    }

    private record Stored(Level level, String hash) {
    }

    private final Path file;
    private final SecureRandom random = new SecureRandom();

    public AssistantAccess(DataFolder dataFolder) {
        this.file = dataFolder.path().resolve(ApplicationCredentials.SECRETS_FOLDER).resolve(FILE);
    }

    /** How far the access goes now; empty when it is off. */
    public Optional<Level> level() {
        return stored().map(Stored::level);
    }

    /** Since when this key and level hold; empty when the access is off. */
    public Optional<Instant> since() {
        try {
            return stored().isEmpty() ? Optional.empty() : Optional.of(Files.getLastModifiedTime(file).toInstant());
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** What the bearer of this key may do; empty for a wrong key and while the access is off. */
    public Optional<Level> levelOf(String key) {
        return stored().filter(stored -> key != null
                && MessageDigest.isEqual(hash(key).getBytes(StandardCharsets.US_ASCII), stored.hash().getBytes(StandardCharsets.US_ASCII))).map(Stored::level);
    }

    /** Switches the access on with a new key, which is returned and can never be read again. A key made earlier stops working. */
    public synchronized String makeKey(Level level) {
        byte[] bytes = new byte[KEY_BYTES];
        random.nextBytes(bytes);
        String key = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        write(new Stored(level, hash(key)));
        return key;
    }

    /** Changes how far the same key goes; false, and nothing changes, when the access is off. */
    public synchronized boolean change(Level level) {
        Optional<Stored> stored = stored();
        stored.ifPresent(now -> write(new Stored(level, now.hash())));
        return stored.isPresent();
    }

    public synchronized void switchOff() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException("The access file could not be removed.", new IOException("delete failed"));
        }
    }

    private Optional<Stored> stored() {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            return lines.size() < 2 || !lines.get(1).matches("[0-9a-f]{64}") ? Optional.empty() : Level.of(lines.get(0)).map(level -> new Stored(level, lines.get(1)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static String hash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Written whole or not at all, and readable by this user only. */
    private void write(Stored stored) {
        try {
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), "assistant-", ".tmp");
            try {
                try {
                    Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // not a POSIX file system: the data folder's own permissions are what is left
                }
                Files.writeString(temporary, stored.level().code() + "\n" + stored.hash() + "\n", StandardCharsets.UTF_8);
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("The access file could not be written.", new IOException("write failed"));
        }
    }
}
