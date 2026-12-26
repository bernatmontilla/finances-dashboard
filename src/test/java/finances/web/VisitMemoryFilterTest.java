package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.data.VisitMemory;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The memory of a visit is on while a page is made, for nothing else, and gone afterwards whatever happened. */
class VisitMemoryFilterTest {

    private final VisitMemoryFilter filter = new VisitMemoryFilter();

    private boolean onDuring(String method) throws Exception {
        AtomicBoolean on = new AtomicBoolean();
        filter.doFilter(new MockHttpServletRequest(method, "/"), new MockHttpServletResponse(), (request, response) -> on.set(VisitMemory.isOn()));
        assertThat(VisitMemory.isOn()).as("after " + method).isFalse();
        return on.get();
    }

    @Test
    void onForAPageAndNotForAFormThatIsSent() throws Exception {
        assertThat(onDuring("GET")).isTrue();
        assertThat(onDuring("POST")).isFalse();
    }

    @Test
    void goneAfterAPageThatFailed() {
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest("GET", "/"), new MockHttpServletResponse(), (request, response) -> {
            throw new IllegalStateException("the page failed");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(VisitMemory.isOn()).isFalse();
    }
}
