package finances.web;

import finances.settings.Theme;
import finances.settings.ThemeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * The theme every page writes on its {@code <html>} element (issue #305), read as {@code @theme.value()}. A page that cannot read it renders as
 * {@code system} instead of failing (the error page included), and the log line holds only the class of the failure.
 */
@Component("theme")
public class ThemeChoice {

    private static final Logger LOG = LoggerFactory.getLogger(ThemeChoice.class);

    private final ThemeService themes;

    ThemeChoice(ThemeService themes) {
        this.themes = themes;
    }

    /** {@code system}, {@code light} or {@code dark}. */
    public String value() {
        try {
            return themes.current().value();
        } catch (DataAccessException e) {
            LOG.warn("The page could not read the theme ({}).", e.getClass().getSimpleName());
            return Theme.SYSTEM.value();
        }
    }

    /** What the colour-scheme meta says: both for system, else the one chosen. */
    public String colorScheme() {
        return switch (value()) {
            case "light" -> "light";
            case "dark" -> "dark";
            default -> "light dark";
        };
    }
}
