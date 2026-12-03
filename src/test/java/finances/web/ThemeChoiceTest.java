package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import finances.settings.Theme;
import finances.settings.ThemeService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The theme every page writes on its html element (issue #305): the stored one, and system (not a failure) when it cannot be read. */
class ThemeChoiceTest {

    @Test
    void writesTheStoredThemeAndTheMatchingColourScheme() {
        ThemeService themes = mock(ThemeService.class);
        ThemeChoice choice = new ThemeChoice(themes);

        when(themes.current()).thenReturn(Theme.LIGHT);
        assertThat(choice.value()).isEqualTo("light");
        assertThat(choice.colorScheme()).isEqualTo("light");
        when(themes.current()).thenReturn(Theme.DARK);
        assertThat(choice.value()).isEqualTo("dark");
        assertThat(choice.colorScheme()).isEqualTo("dark");
        when(themes.current()).thenReturn(Theme.SYSTEM);
        assertThat(choice.value()).isEqualTo("system");
        assertThat(choice.colorScheme()).isEqualTo("light dark");
    }

    @Test
    void fallsBackToSystemInsteadOfFailingWhenTheDatabaseCannotBeRead() {
        ThemeService themes = mock(ThemeService.class);
        when(themes.current()).thenThrow(new DataAccessResourceFailureException("down: NL51XMPL0000000001"));
        ThemeChoice choice = new ThemeChoice(themes);

        assertThat(choice.value()).isEqualTo("system");
        assertThat(choice.colorScheme()).isEqualTo("light dark");
    }
}
