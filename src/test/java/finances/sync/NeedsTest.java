package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.Needs.Kind;
import finances.sync.Needs.Need;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The order of urgency of what needs the owner (issue #724): a unit test, no web layer. */
class NeedsTest {

    private static Need need(Kind kind) {
        return new Need(kind, 2, null);
    }

    @Test
    void oneNeedOfEveryKindInAnyOrderComesOutInTheOrderOfUrgency() {
        List<Need> expected = new ArrayList<>();
        for (Kind kind : List.of(Kind.CONSENT_EXPIRED, Kind.SOURCE_CHANGED, Kind.ACCOUNTS_STALE, Kind.AFTER_TAX_STALE, Kind.PRIVATE_EXPENSES_STALE, Kind.BUSINESS_FIXED_COSTS_STALE,
                Kind.FORECAST_BELOW_ZERO, Kind.FORECAST_BELOW_THRESHOLD, Kind.CONSENT_ENDS, Kind.NOTIFICATION_FAILED, Kind.BACKUP_FAILED, Kind.TO_CATEGORISE,
                Kind.FIXED_COSTS, Kind.TRANSFERS, Kind.INCOME, Kind.SPLITS)) {
            expected.add(need(kind));
        }
        assertThat(Kind.values()).as("a kind added to the enum belongs in this list").hasSize(expected.size());
        for (long seed = 1; seed <= 20; seed++) {
            List<Need> shuffled = new ArrayList<>(expected);
            Collections.shuffle(shuffled, new Random(seed));
            assertThat(Needs.ordered(shuffled)).as("seed " + seed).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void theConsentThatEndsFirstComesFirst() {
        Need later = new Need(Kind.CONSENT_ENDS, 10, 7L);
        Need sooner = new Need(Kind.CONSENT_ENDS, 3, 9L);
        assertThat(Needs.ordered(List.of(later, sooner))).containsExactly(sooner, later);
    }

    @Test
    void consentsThatEndOnTheSameDayComeInTheOrderOfTheirReference() {
        Need second = new Need(Kind.CONSENT_ENDS, 3, 9L);
        Need first = new Need(Kind.CONSENT_ENDS, 3, 7L);
        assertThat(Needs.ordered(List.of(second, first))).containsExactly(first, second);
    }

    @Test
    void changedSourcesComeAfterTaxFirstThenPrivateExpensesThenBusinessFixedCosts() {
        Need business = new Need(Kind.SOURCE_CHANGED, 0, Needs.BUSINESS_FIXED_COSTS);
        Need privateExpenses = new Need(Kind.SOURCE_CHANGED, 0, Needs.PRIVATE_EXPENSES);
        Need afterTax = new Need(Kind.SOURCE_CHANGED, 0, Needs.AFTER_TAX);
        assertThat(Needs.ordered(List.of(business, afterTax, privateExpenses))).containsExactly(afterTax, privateExpenses, business);
    }

    @Test
    void expiredConsentsKeepTheOrderOfTheirReference() {
        Need b = new Need(Kind.CONSENT_EXPIRED, 0, 5L);
        Need a = new Need(Kind.CONSENT_EXPIRED, 0, 2L);
        assertThat(Needs.ordered(List.of(b, a))).containsExactly(a, b);
    }

    @Test
    void aCountKindWithNothingWaitingIsDropped() {
        Need none = new Need(Kind.TO_CATEGORISE, 0, null);
        Need negative = new Need(Kind.SPLITS, -1, null);
        Need some = new Need(Kind.TRANSFERS, 1, null);
        assertThat(Needs.ordered(List.of(none, negative, some))).containsExactly(some);
    }

    @Test
    void aConsentThatEndsTodayIsStillANeed() {
        Need today = new Need(Kind.CONSENT_ENDS, 0, 1L);
        assertThat(Needs.ordered(List.of(today))).containsExactly(today);
    }

    @Test
    void nothingGivesNothingAndTheInputIsNotChanged() {
        assertThat(Needs.ordered(List.of())).isEmpty();
        List<Need> input = new ArrayList<>(List.of(need(Kind.SPLITS), need(Kind.CONSENT_EXPIRED)));
        Needs.ordered(input);
        assertThat(input).extracting(Need::kind).containsExactly(Kind.SPLITS, Kind.CONSENT_EXPIRED);
    }

    @Test
    void twoEqualNeedsOfTheSameKindBothStayInTheirInputOrder() {
        record Tagged(String tag, Need need) {
        }
        Need same = new Need(Kind.TO_CATEGORISE, 3, null);
        List<Tagged> out = Needs.orderedBy(List.of(new Tagged("a", same), new Tagged("b", need(Kind.CONSENT_EXPIRED)), new Tagged("c", same)), Tagged::need);
        assertThat(out).extracting(Tagged::tag).containsExactly("b", "a", "c");
    }
}
