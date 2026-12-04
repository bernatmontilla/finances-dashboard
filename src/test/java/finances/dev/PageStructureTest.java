package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PageStructureTest {

    @Test
    void aWellFormedPageHasNoProblem() {
        String page = PageStructure.shell("<h1>A</h1><h2>B</h2><h3>C</h3><h2>D</h2><figure><svg aria-hidden=\"true\"></svg><figcaption>x</figcaption></figure>"
                + "<svg role=\"img\" aria-label=\"x\"></svg><svg class=\"budget-bar\" aria-hidden=\"true\"></svg>");
        assertThat(PageStructure.problems("page", page)).isEmpty();
    }

    @Test
    void itRefusesTwoOrNoHeadingOneAndASkippedLevel() {
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><h1>B</h1>"))).anyMatch(p -> p.contains("2 h1"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h2>A</h2>"))).anyMatch(p -> p.contains("0 h1"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><h3>B</h3>"))).anyMatch(p -> p.contains("h1 to h3"));
    }

    @Test
    void itRefusesAFooterInsideMainAndAMissingLandmark() {
        assertThat(PageStructure.problems("page", "<header><nav></nav></header><main><h1>A</h1><footer></footer></main>")).isNotEmpty();
        assertThat(PageStructure.problems("page", "<nav></nav><main><h1>A</h1></main><footer></footer>")).anyMatch(p -> p.contains("0 <header>"));
    }

    @Test
    void itRefusesAnSvgWithoutATextAlternative() {
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><svg></svg>"))).anyMatch(p -> p.contains("svg"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><svg aria-hidden=\"true\"></svg>"))).anyMatch(p -> p.contains("svg"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><svg class=\"bars\"></svg>"))).anyMatch(p -> p.contains("svg"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><svg class=\"toolbar\" aria-hidden=\"true\"></svg>"))).anyMatch(p -> p.contains("svg"));
        assertThat(PageStructure.problems("page", PageStructure.shell("<h1>A</h1><figure><svg aria-hidden=\"true\"></svg></figure>"))).anyMatch(p -> p.contains("svg"));
    }
}
