package finances.outbound;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Which source an address is (issues #45, #626): a SHA-256, lower-case hex, of scheme, host and path. The scheme and the host are lower-cased
 * and an empty path is {@code /}; the port, user info, query and fragment are not part of it. One rule for every source, so that the same
 * address is the same source whichever client reads it. It is stored with what the source brought and is never shown, logged, exported or put
 * in an exception message.
 */
public final class SourceFingerprint {

    private SourceFingerprint() {
    }

    /** The fingerprint of the address, or empty when there is none. */
    public static Optional<String> of(URI url) {
        if (url == null) {
            return Optional.empty();
        }
        String path = url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath();
        String identity = url.getScheme().toLowerCase(Locale.ROOT) + "://" + url.getHost().toLowerCase(Locale.ROOT) + path;
        try {
            return Optional.of(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available.");
        }
    }
}
