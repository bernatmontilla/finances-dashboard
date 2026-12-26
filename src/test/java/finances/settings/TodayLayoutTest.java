package finances.settings;

import static finances.settings.TodayLayout.Block.ACCOUNTS;
import static finances.settings.TodayLayout.Block.BUDGETS;
import static finances.settings.TodayLayout.Block.COMING;
import static finances.settings.TodayLayout.Block.GOALS;
import static finances.settings.TodayLayout.Block.NEEDS;
import static finances.settings.TodayLayout.Block.NUMBER;
import static finances.settings.TodayLayout.Block.RESERVED;
import static finances.settings.TodayLayout.Block.SPENT;
import static org.assertj.core.api.Assertions.assertThat;

import finances.settings.TodayLayout.Item;
import finances.settings.TodayLayout.Part;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What Today shows and in which order. Pure, no database. */
class TodayLayoutTest {

    private static String shape(String stored, Set<TodayLayout.Block> always, Set<TodayLayout.Block> empty) {
        StringBuilder shape = new StringBuilder();
        for (Part part : TodayLayout.parts(TodayLayout.read(stored), always, empty)) {
            shape.append(part.kind()).append(part.cells());
        }
        return shape.toString();
    }

    private static String shape(String stored) {
        return shape(stored, Set.of(), Set.of());
    }

    @Test
    void withNothingStoredEveryBlockIsShownInTheOrderOfTheApp() {
        assertThat(TodayLayout.read(null)).extracting(Item::block).containsExactly(SPENT, NUMBER, NEEDS, COMING, BUDGETS, RESERVED, GOALS, ACCOUNTS);
        assertThat(TodayLayout.read(" ")).allMatch(Item::shown);
        assertThat(shape(null)).isEqualTo("spent[[spent]]top[[number, needs]]grid[[coming], [budgets, reserved, goals], [accounts]]");
    }

    @Test
    void aNameItDoesNotKnowOrTwiceIsLeftOutAndAMissingOneIsShownAtTheEnd() {
        assertThat(TodayLayout.read("accounts weather accounts -spent")).startsWith(new Item(ACCOUNTS, true), new Item(SPENT, false), new Item(NUMBER, true)).hasSize(8);
    }

    @Test
    void whatNeedsTheOwnerIsShownWhateverIsStored() {
        assertThat(TodayLayout.read("-needs -number")).startsWith(new Item(NEEDS, true), new Item(NUMBER, false));
    }

    @Test
    void neighboursShareAGridAndAStackWhateverTheirOrder() {
        assertThat(shape("reserved budgets coming spent needs number accounts -goals"))
                .isEqualTo("grid[[reserved, budgets], [coming]]spent[[spent]]top[[needs]]top[[number]]grid[[accounts]]");
        assertThat(shape("number -spent needs budgets -coming accounts reserved -goals")).as("what is hidden parts no neighbours")
                .isEqualTo("top[[number, needs]]grid[[budgets], [accounts], [reserved]]");
    }

    @Test
    void anEmptyBlockIsLeftOutAndOneThatIsNeededIsThereAlthoughItWasHidden() {
        assertThat(shape("-accounts", Set.of(ACCOUNTS), Set.of(BUDGETS, RESERVED, GOALS, SPENT))).isEqualTo("grid[[accounts]]top[[number, needs]]grid[[coming]]");
    }

    @Test
    void aBlockMovesOnePlaceAndStopsAtTheEnds() {
        List<TodayLayout.Block> order = List.of(SPENT, NUMBER, NEEDS);
        assertThat(TodayLayout.moved(order, NEEDS, true)).containsExactly(SPENT, NEEDS, NUMBER);
        assertThat(TodayLayout.moved(order, SPENT, false)).containsExactly(NUMBER, SPENT, NEEDS);
        assertThat(TodayLayout.moved(order, SPENT, true)).isEqualTo(order);
        assertThat(TodayLayout.moved(order, NEEDS, false)).isEqualTo(order);
        assertThat(TodayLayout.moved(order, ACCOUNTS, true)).isEqualTo(order);
    }
}
