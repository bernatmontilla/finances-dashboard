package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Which number Today shows for a {@code ?scope=} value (issue #724): anything unknown is Private, never an error. */
class HeadlineScopeTest {

    @Test
    void businessAndTotalAreKnownAndEverythingElseIsPrivate() {
        assertThat(HeadlineViews.scopeOf("business")).isEqualTo("business");
        assertThat(HeadlineViews.scopeOf("total")).isEqualTo("total");
        assertThat(HeadlineViews.scopeOf("private")).isEqualTo("private");
        assertThat(HeadlineViews.scopeOf(null)).isEqualTo("private");
        assertThat(HeadlineViews.scopeOf("")).isEqualTo("private");
        assertThat(HeadlineViews.scopeOf("nonsense")).isEqualTo("private");
        assertThat(HeadlineViews.scopeOf("BUSINESS")).isEqualTo("private");
    }
}
