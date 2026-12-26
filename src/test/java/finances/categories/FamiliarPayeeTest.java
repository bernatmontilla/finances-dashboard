package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** When a payee is familiar: its two newest separate choices are the same category. Pure, no database. */
class FamiliarPayeeTest {

    private static final long GROCERIES = 1;
    private static final long SHOPPING = 2;

    private static FamiliarPayee choices(Object... categoryThenMoment) {
        return after(2, categoryThenMoment);
    }

    private static FamiliarPayee after(int needed, Object... categoryThenMoment) {
        FamiliarPayee payee = new FamiliarPayee(needed);
        for (int i = 0; i < categoryThenMoment.length; i += 2) {
            payee.older((Long) categoryThenMoment[i], (String) categoryThenMoment[i + 1]);
        }
        return payee;
    }

    @Test
    void twoSeparateEqualChoicesMakeAPayeeFamiliar() {
        assertThat(choices().category()).isEmpty();
        assertThat(choices(GROCERIES, "T2").category()).as("once is not enough").isEmpty();
        assertThat(choices(GROCERIES, "T2", GROCERIES, "T1").category()).contains(GROCERIES);
    }

    @Test
    void severalRowsSetInOneActionAreOneChoice() {
        assertThat(choices(GROCERIES, "T2", GROCERIES, "T2", GROCERIES, "T2").category()).isEmpty();
        assertThat(choices(GROCERIES, "T2", GROCERIES, "T2", GROCERIES, "T1").category()).contains(GROCERIES);
        assertThat(choices(GROCERIES, "T2", GROCERIES, "T1", SHOPPING, "T1").category()).as("one action with two answers is no answer").isEmpty();
    }

    @Test
    void onlyTheTwoNewestChoicesCount() {
        assertThat(choices(GROCERIES, "T3", GROCERIES, "T2", SHOPPING, "T1").category()).contains(GROCERIES);
        assertThat(choices(SHOPPING, "T3", GROCERIES, "T2", GROCERIES, "T1").category()).as("a correction stops it").isEmpty();
    }

    @Test
    void theOwnerCanAskForOneOrThreeChoices() {
        assertThat(after(1, GROCERIES, "T1").category()).contains(GROCERIES);
        assertThat(after(1, GROCERIES, "T2", SHOPPING, "T1").category()).as("only the newest counts").contains(GROCERIES);
        assertThat(after(1, GROCERIES, "T2", SHOPPING, "T2").category()).as("one action with two answers").isEmpty();
        assertThat(after(3, GROCERIES, "T3", GROCERIES, "T2").category()).isEmpty();
        assertThat(after(3, GROCERIES, "T3", GROCERIES, "T2", GROCERIES, "T1").category()).contains(GROCERIES);
        assertThat(after(3, GROCERIES, "T3", GROCERIES, "T2", SHOPPING, "T1").category()).isEmpty();
    }

    @Test
    void sayingNoCategoryIsAChoiceToo() {
        assertThat(choices(null, "T3", GROCERIES, "T2", GROCERIES, "T1").category()).isEmpty();
        assertThat(choices(null, "T2", null, "T1").category()).as("nothing to file under").isEmpty();
    }
}
