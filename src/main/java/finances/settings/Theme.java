package finances.settings;

import java.util.Locale;
import java.util.Optional;

/** The theme the owner chose (issue #305): follow the device, or always light, or always dark. {@link #value()} is what is stored and written on the page. */
public enum Theme {
    SYSTEM, LIGHT, DARK;

    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The theme with this stored or posted value, or nothing for a missing or unknown one. */
    public static Optional<Theme> of(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (Theme theme : values()) {
            if (theme.value().equals(value)) {
                return Optional.of(theme);
            }
        }
        return Optional.empty();
    }
}
