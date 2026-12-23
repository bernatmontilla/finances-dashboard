package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FirstSetup.Facts;
import finances.sync.FirstSetup.Item;
import finances.sync.FirstSetup.State;
import finances.sync.FirstSetup.Step;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The steps of the first setup, from what is stored: no database, no web layer. */
class FirstSetupTest {

    private static final Facts NOTHING = new Facts(0, 0, null, false, false, 0, 0, 0, 0, 0);

    private static State state(Facts facts, Step step) {
        return FirstSetup.steps(facts).items().stream().filter(item -> item.step() == step).map(Item::state).findFirst().orElse(null);
    }

    private static Facts old(long total, long handled) {
        return new Facts(1, 0, null, false, false, 0, total, handled, 0, 0);
    }

    @Test
    void anEmptyInstallationStartsWithTheBanksAndTheRestComesLater() {
        FirstSetup.Steps setup = FirstSetup.steps(NOTHING);
        List<Item> steps = setup.items();

        assertThat(steps).extracting(Item::step).containsExactly(Step.BANKS, Step.OWN_IBANS, Step.CATEGORIES, Step.FIXED_COSTS);
        assertThat(steps).extracting(Item::state).containsExactly(State.OPEN, State.LATER, State.LATER, State.LATER);
        assertThat(setup.unfinished()).isTrue();
        assertThat(setup.noAccounts()).isTrue();
    }

    @Test
    void anAccountOfALinkedBankThatWasNotAddedKeepsTheBanksOpenAndSaysWhere() {
        Item banks = FirstSetup.steps(new Facts(3, 2, 7L, false, false, 0, 0, 0, 0, 0)).items().getFirst();

        assertThat(banks).isEqualTo(new Item(Step.BANKS, State.OPEN, 2, 7L));
    }

    @Test
    void theBusinessCardIsAStepOnlyWithABusinessAndIsDoneOnceTheBookkeepingToolAnswered() {
        assertThat(state(old(0, 0), Step.BUSINESS_CARD)).isNull();
        assertThat(state(new Facts(1, 0, null, true, false, 0, 0, 0, 0, 0), Step.BUSINESS_CARD)).isEqualTo(State.OPEN);
        assertThat(state(new Facts(1, 0, null, true, true, 0, 0, 0, 0, 0), Step.BUSINESS_CARD)).isEqualTo(State.DONE);
    }

    @Test
    void theCategoriesAreCheckedFromFourInFiveOldTransactionsOn() {
        assertThat(state(old(0, 0), Step.CATEGORIES)).isEqualTo(State.LATER);
        assertThat(state(old(100, 79), Step.CATEGORIES)).isEqualTo(State.OPEN);
        assertThat(state(old(100, 80), Step.CATEGORIES)).isEqualTo(State.DONE);
        assertThat(FirstSetup.steps(old(100, 79)).items().get(2).count()).as("what is left").isEqualTo(21);
    }

    @Test
    void oneConfirmedFixedCostIsEnoughSoALaterProposalDoesNotStartTheSetupAgain() {
        assertThat(state(new Facts(1, 0, null, false, false, 0, 0, 0, 0, 3), Step.FIXED_COSTS)).isEqualTo(State.OPEN);
        assertThat(state(new Facts(1, 0, null, false, false, 0, 0, 0, 1, 3), Step.FIXED_COSTS)).isEqualTo(State.DONE);
    }

    @Test
    void ownIbansThatMayNotExistAndStepsWithNothingToDoNeverKeepTheListOpen() {
        FirstSetup.Steps setup = FirstSetup.steps(old(0, 0));

        assertThat(setup.items()).extracting(Item::state).containsExactly(State.DONE, State.OPTIONAL, State.LATER, State.LATER);
        assertThat(setup.unfinished()).isFalse();
    }
}
