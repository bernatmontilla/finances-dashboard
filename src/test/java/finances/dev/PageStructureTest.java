package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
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

    private static List<String> problemsOf(String main) {
        return PageStructure.problems("page", PageStructure.shell("<h1>A</h1>" + main));
    }

    @Test
    void itRefusesALinkAButtonAndASummaryWithoutAName() {
        assertThat(problemsOf("<button></button>")).singleElement().asString().contains("<button> has no name");
        assertThat(problemsOf("<a href=\"/x\">\u2192</a>")).singleElement().asString().contains("<a> has no name");
        assertThat(problemsOf("<details><summary><span aria-hidden=\"true\">?</span></summary></details>")).singleElement().asString().contains("<summary>");
        assertThat(problemsOf("<button type=\"submit\"><span aria-hidden=\"true\">+</span> &times; </button>")).hasSize(1);
        assertThat(problemsOf("<a href=\"/x\" aria-label=\"\">\u00d7</a>")).as("an empty aria-label is no name").hasSize(1);
    }

    @Test
    void itAcceptsALinkAButtonAndASummaryWithAName() {
        assertThat(problemsOf("<button aria-label=\"Close\">\u00d7</button>")).isEmpty();
        assertThat(problemsOf("<a href=\"/x\">Corner Grocery</a>")).isEmpty();
        assertThat(problemsOf("<a href=\"/x\" aria-labelledby=\"t\">\u2192</a><a id=\"anchor\"></a>")).isEmpty();
        assertThat(problemsOf("<summary>Details <span aria-hidden=\"true\">\u25be</span></summary><a href=\"/x\">12</a>")).isEmpty();
        assertThat(problemsOf("<a href=\"/x\"><img src=\"/i.png\" alt=\"Home\"></a><a href=\"/y\"><svg role=\"img\" aria-label=\"Back\"></svg></a>")).isEmpty();
    }

    @Test
    void itRefusesASpokenNameWithoutTheVisibleWordsAndAcceptsOneThatHasThem() {
        assertThat(problemsOf("<button aria-label=\"Leave the old rows of Example Gym uncategorised\">Leave these uncategorised</button>"))
                .singleElement().asString().contains("does not have its visible words");
        assertThat(problemsOf("<button aria-label=\"Leave these uncategorised: Example Gym\">Leave these\n  uncategorised</button>")).isEmpty();
        assertThat(problemsOf("<a href=\"/x\" aria-label=\"Rows of Example Gym &amp; Co\"><span aria-hidden=\"true\">?</span> Gym &amp; Co</a>")).isEmpty();
        assertThat(problemsOf("<button aria-label=\"Close\">\u00d7</button>")).as("a sign is no word").isEmpty();
    }

    @Test
    void itRefusesACardWithTwoFilledButtons() {
        assertThat(problemsOf("<section class=\"card\"><button class=\"filled\">A</button><a class=\"button filled\" href=\"/x\">B</a></section>"))
                .singleElement().asString().contains("2 filled buttons");
    }

    @Test
    void itAcceptsOneFilledButtonPerCardAlsoWhenCardsAreNestedOrSideBySide() {
        assertThat(problemsOf("<section class=\"card\"><button class=\"filled\">A</button><div class=\"card wide\"><button class=\"filled\">B</button></div></section>")).isEmpty();
        assertThat(problemsOf("<div class=\"card\"><button class=\"filled\">A</button></div><div class=\"card\"><button class=\"filled\">B</button></div>")).isEmpty();
        assertThat(problemsOf("<div class=\"cards\"><div class=\"need-card\"><button class=\"filled\">A</button><button class=\"filled\">B</button></div></div>")).as("not the token card").isEmpty();
        assertThat(problemsOf("<div class=\"card\"><div><button class=\"filled\">A</button></div><button class=\"outlined\">B</button></div>")).isEmpty();
    }
}
