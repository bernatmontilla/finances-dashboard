package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * What every rendered page must hold about script (issue #306): the one local script file and nothing else. No inline script, no
 * event-handler attribute, no {@code javascript:} address. It replaces the old "no {@code <script} at all" assertions of the page tests.
 */
final class PageAssertions {

    static final String THE_TAG = "<script src=\"/app.js\" defer></script>";
    private static final Pattern EVENT_ATTRIBUTE = Pattern.compile("(?i)\\s(th:)?on[a-z]+\\s*=");

    /** For {@code assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT)} inside an assertion chain. */
    static final Consumer<String> ONLY_THE_APP_SCRIPT = PageAssertions::assertScriptOnlyFromTheApp;

    private PageAssertions() {
    }

    static void assertScriptOnlyFromTheApp(String html) {
        assertThat(html).as("exactly the one local script tag").containsOnlyOnce("<script");
        assertThat(html).as("exactly the one local script tag").containsOnlyOnce(THE_TAG);
        assertThat(EVENT_ATTRIBUTE.matcher(html).find()).as("an on...= attribute").isFalse();
        assertThat(html).as("a javascript: address").doesNotContainIgnoringCase("javascript:");
    }
}
