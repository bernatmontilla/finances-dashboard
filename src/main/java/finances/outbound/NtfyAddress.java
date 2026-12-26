package finances.outbound;

import finances.data.DataFolder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The address of the notification channel the owner set in Settings (docs/decisions/phone-setup.md): the file {@code secrets/ntfy-address} in the
 * data folder, the topic address on the first line and, when a message may link back, the dashboard's own address on the second. On a public
 * server the topic name works as a password, so it is kept like one: readable by this user only, in no backup, never logged, and quoted by no
 * exception. It wins over {@code finances.outbound.ntfy.url}. It is read on every use; a file that holds no usable address counts as none.
 */
@Component
public class NtfyAddress {

    public static final String FILE = "ntfy-address";
    /** What ntfy accepts as the name of a topic. */
    private static final String TOPIC = "[A-Za-z0-9_-]{1,64}";
    /** No letter or digit that is easily taken for another one: on some phones the name is typed over. */
    private static final String LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int RANDOM_LETTERS = 20;
    private static final int MAX_LENGTH = 500;

    /** The topic address, and the address of the dashboard a message links back to (null: a message has no link). */
    public record Channel(URI url, String clickBase) {

        /** The name to subscribe to. */
        public String topic() {
            return url.getPath().substring(url.getPath().lastIndexOf('/') + 1);
        }

        /** The server, without the topic. */
        public String server() {
            String whole = url.toString();
            return whole.substring(0, whole.lastIndexOf('/'));
        }

        /** Opens the topic in the Android app and subscribes to it (docs.ntfy.sh, "ntfy:// links"). */
        public String appLink(String displayName) {
            String shown = URLEncoder.encode(displayName, StandardCharsets.UTF_8);
            return "ntfy://" + url.getRawAuthority() + url.getRawPath() + "?display=" + shown + ("http".equals(url.getScheme()) ? "&secure=false" : "");
        }

        /** Without the address: a record is easily logged. */
        @Override
        public String toString() {
            return "Channel[...]";
        }
    }

    private final Path file;
    private final URI publicServer;
    private final SecureRandom random = new SecureRandom();

    public NtfyAddress(DataFolder dataFolder, @Value("${finances.outbound.ntfy.public-server:https://ntfy.sh}") String publicServer) {
        this.file = dataFolder.path().resolve(ApplicationCredentials.SECRETS_FOLDER).resolve(FILE);
        this.publicServer = NtfyClient.checked(publicServer, "finances.outbound.ntfy.public-server");
    }

    /** What the owner set, or empty. */
    public Optional<Channel> channel() {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            return lines.isEmpty() ? Optional.empty() : parsed(lines.get(0), lines.size() > 1 ? lines.get(1) : null);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Since when messages go to this address (the moment the file was written); empty without one. */
    public Optional<Instant> since() {
        try {
            return channel().isEmpty() ? Optional.empty() : Optional.of(Files.getLastModifiedTime(file).toInstant());
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** Whether an address is on the public server, where the topic name is the only secret. */
    boolean onPublicServer(Channel channel) {
        return publicServer != null && publicServer.getHost().equalsIgnoreCase(channel.url().getHost()) && publicServer.getPort() == channel.url().getPort();
    }

    /** The host of the public server the button uses, or null when the installer switched that off with an empty property. */
    public String publicHost() {
        return publicServer == null ? null : publicServer.getHost();
    }

    /** Makes and stores an address with a random name on the public server; false when there is no public server. */
    public boolean makeRandom(String clickBase) {
        if (publicServer == null) {
            return false;
        }
        StringBuilder name = new StringBuilder("finances-");
        for (int i = 0; i < RANDOM_LETTERS; i++) {
            name.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        }
        String server = publicServer.toString();
        return set((server.endsWith("/") ? server : server + "/") + name, clickBase);
    }

    /**
     * Stores what the owner typed; false, and nothing stored, when it is not the address of a topic. A {@code clickBase} that cannot be a link is
     * left out: the address itself is good.
     */
    public boolean set(String url, String clickBase) {
        Optional<Channel> channel = parsed(url, clickBase);
        channel.ifPresent(this::write);
        return channel.isPresent();
    }

    /** Back to what the installer configured, if anything. */
    public void remove() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException("The address file could not be removed.", new IOException("delete failed"));
        }
    }

    private static Optional<Channel> parsed(String url, String clickBase) {
        try {
            if (url == null || url.isBlank() || url.length() > MAX_LENGTH) {
                return Optional.empty();
            }
            URI address = NtfyClient.checked(url, "address");
            String path = address.getRawPath();
            if (path == null || !path.matches("(/[A-Za-z0-9._~-]+)*/" + TOPIC)) {
                return Optional.empty();
            }
            return Optional.of(new Channel(address, link(clickBase)));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static String link(String clickBase) {
        try {
            return NtfyClient.checkedBase(clickBase, "address");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Written whole or not at all, and readable by this user only. */
    private void write(Channel channel) {
        try {
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), "address-", ".tmp");
            try {
                try {
                    Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // not a POSIX file system: the data folder's own permissions are what is left
                }
                Files.writeString(temporary, channel.url() + "\n" + (channel.clickBase() == null ? "" : channel.clickBase() + "\n"), StandardCharsets.UTF_8);
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            // The cause is dropped: nothing about the content may travel into a message.
            throw new UncheckedIOException("The address file could not be written.", new IOException("write failed"));
        }
    }
}
