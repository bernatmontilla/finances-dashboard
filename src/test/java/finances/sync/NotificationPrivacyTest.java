package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.Money;
import finances.money.SpendingSignals;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The privacy rule of every notification (issue #318, docs/decisions/arch-notifications-ntfy.md), and the limits of a message. Every kind of
 * notification is built from the facts below with the switch <em>include amounts and names</em> off and on. Off, a message holds no amount,
 * counterparty, fixed-cost or account name, no person and no IBAN. On, it may hold amounts and those names, but never a person's name or an IBAN.
 *
 * <p>Each later row that adds a {@link NotificationKind} adds its fixture to {@link #FIXTURES}; the test fails for a kind that has none, so a
 * kind cannot be sent without being checked. Fictional data only.
 */
class NotificationPrivacyTest {

    /** What an event knows, all of it fictional: the things a message must keep out. */
    static final String AMOUNT = "1,234.56";
    static final String COUNTERPARTY = "Corner Grocery";
    static final String OTHER_COUNTERPARTY = "Example Telecom";
    static final String ACCOUNT_NAME = "Everyday current account";
    static final String FIXED_COST_NAME = "Example Gym membership";
    static final String PERSON = "Robin Example";
    static final String OWNER = "Sam Voorbeeld";
    static final String OTHER_PERSON = "Alex Sample";
    static final String IBAN = "NL10SHOP0000000101";
    static final String OWN_IBAN = "NL51XMPL0000000001";

    /** One builder call per kind: the switch in, the message out. Add a line per kind. */
    static final Map<NotificationKind, Function<Boolean, NotificationMessage>> FIXTURES = new EnumMap<>(NotificationKind.class);

    static {
        // TEST has no facts: nothing can leak, and the same message is built either way.
        FIXTURES.put(NotificationKind.TEST, include -> NotificationMessages.test());
        // Issue #319: what the events know is the account name, the holder, the IBAN and the bank (Example Bank); the switch only adds the account name.
        FIXTURES.put(NotificationKind.CONSENT_ENDING, include -> NotificationMessages.consentEnding(5, List.of(ACCOUNT_NAME), include));
        FIXTURES.put(NotificationKind.SOURCE_FAILED, include -> NotificationMessages.sourceFailed(NotificationMessages.Source.BANK, ACCOUNT_NAME, include));
        // Issue #320: what these events know is amounts, the date of the forecast's low point and, for a budget, the owner's own label (sent as typed).
        FIXTURES.put(NotificationKind.BUDGET_PASSED, include -> NotificationMessages.budgetPassed("Going out", Money.eur(123456), include, false));
        FIXTURES.put(NotificationKind.BUDGET_NEAR,
                include -> NotificationMessages.budgetNear("Going out", Money.eur(123456), Money.eur(1234567), include, false));
        FIXTURES.put(NotificationKind.FREE_TO_SPEND_LOW, include -> NotificationMessages.freeToSpendLow(Money.eur(-123456), include, false));
        // Issue #439: Business available knows its figure; the switch adds it.
        FIXTURES.put(NotificationKind.BUSINESS_AVAILABLE_LOW, include -> NotificationMessages.businessAvailableLow(Money.eur(-123456), include, false));
        FIXTURES.put(NotificationKind.FORECAST_LOW, include -> NotificationMessages.forecastLow(Money.eur(-123456), LocalDate.parse("2026-12-18"), include, false));
        // Issue #321: what these events know is amounts, the fixed cost's name, the expected date, the counterparty and, for a goal, the owner's own label
        // (sent as typed) and the account's name. The switch adds amounts, the fixed cost's name, the counterparty and, for a goal, the account shortfall and the account's name (issue #459).
        FIXTURES.put(NotificationKind.FIXED_COST_PRICE_CHANGED,
                include -> NotificationMessages.fixedCostPriceChanged("Gym membership", COUNTERPARTY, Money.eur(123456), Money.eur(12345), include));
        FIXTURES.put(NotificationKind.FIXED_COST_MISSING,
                include -> NotificationMessages.fixedCostMissing("Gym membership", COUNTERPARTY, LocalDate.parse("2026-11-05"), Money.eur(123456), include));
        FIXTURES.put(NotificationKind.GOAL_UNDER_WATER, include -> NotificationMessages.goalUnderWater("Holiday", ACCOUNT_NAME, Money.eur(123456), include));
        // Issue #458: a goal past its target date knows the owner's own label, the target amount and its date; the switch adds the amount and the date.
        FIXTURES.put(NotificationKind.GOAL_PAST_DATE,
                include -> NotificationMessages.goalPastDate("Holiday", ACCOUNT_NAME, Money.eur(123456), LocalDate.parse("2026-11-20"), include));
        // docs/decisions/spending-messages.md: these events know amounts, the owner's own label of the category and the counterparty; the switch adds the amounts and the counterparty.
        FIXTURES.put(NotificationKind.SPENDING_HIGH,
                include -> NotificationMessages.spendingHigh(12, "Going out", YearMonth.of(2026, 11), Money.eur(1234567), Money.eur(123456), include, false));
        FIXTURES.put(NotificationKind.FIXED_COST_FOUND,
                include -> NotificationMessages.fixedCostFound(List.of(new FixedCostGoalNotifier.Found(3, COUNTERPARTY, Money.eur(123456))), include));
        FIXTURES.put(NotificationKind.WEEKLY_SPENDING, include -> NotificationMessages.weeklySpending(SpendingSignals.Level.MORE, LocalDate.parse("2026-11-28"),
                Money.eur(1234567), Money.eur(123456), "Going out", Money.eur(123456), COUNTERPARTY, include, false));
        FIXTURES.put(NotificationKind.BACKUP_FAILED, include -> NotificationMessages.backupFailed());
        FIXTURES.put(NotificationKind.WEEKLY_DIGEST, include -> NotificationMessages.weeklyDigest(3, 1, 2));
    }

    /** Issue #463: one builder call per money warning with a stale part. Whatever the switch says, no amount leaves (hard rule 9). */
    static final Map<NotificationKind, Function<Boolean, NotificationMessage>> STALE_FIXTURES = new EnumMap<>(NotificationKind.class);

    static {
        STALE_FIXTURES.put(NotificationKind.BUDGET_PASSED, include -> NotificationMessages.budgetPassed("Going out", Money.eur(123456), include, true));
        STALE_FIXTURES.put(NotificationKind.BUDGET_NEAR, include -> NotificationMessages.budgetNear("Going out", Money.eur(123456), Money.eur(1234567), include, true));
        STALE_FIXTURES.put(NotificationKind.FREE_TO_SPEND_LOW, include -> NotificationMessages.freeToSpendLow(Money.eur(-123456), include, true));
        STALE_FIXTURES.put(NotificationKind.BUSINESS_AVAILABLE_LOW, include -> NotificationMessages.businessAvailableLow(Money.eur(-123456), include, true));
        STALE_FIXTURES.put(NotificationKind.SPENDING_HIGH,
                include -> NotificationMessages.spendingHigh(12, "Going out", YearMonth.of(2026, 11), Money.eur(1234567), Money.eur(123456), include, true));
        STALE_FIXTURES.put(NotificationKind.WEEKLY_SPENDING, include -> NotificationMessages.weeklySpending(SpendingSignals.Level.LESS, LocalDate.parse("2026-11-28"),
                Money.eur(123456), Money.eur(1234567), "Going out", Money.eur(123456), COUNTERPARTY, include, true));
        STALE_FIXTURES.put(NotificationKind.FORECAST_LOW,
                include -> NotificationMessages.forecastLow(Money.eur(-123456), LocalDate.parse("2026-12-18"), include, true));
    }

    private static final List<String> MUST_NOT_HOLD_WHEN_OFF = List.of("Example Bank", "1,234.56", "1234.56", "123456", COUNTERPARTY, OTHER_COUNTERPARTY,
            ACCOUNT_NAME, FIXED_COST_NAME, PERSON, OWNER, OTHER_PERSON, IBAN, OWN_IBAN);
    private static final List<String> MUST_NEVER_HOLD = List.of("Example Bank", PERSON, OWNER, OTHER_PERSON, IBAN, OWN_IBAN);
    private static final Pattern IBAN_SHAPE = Pattern.compile("\\b[A-Z]{2}\\d{2}[A-Z0-9]{4}\\d{7,}[A-Z0-9]{0,16}\\b");

    /** What in a message breaks the rule; empty when it keeps it. */
    static List<String> leaks(NotificationMessage message, List<String> forbidden, boolean anyIban) {
        List<String> found = new ArrayList<>();
        String haystack = message.title() + "\n" + message.text();
        for (String word : forbidden) {
            if (haystack.contains(word)) {
                found.add(word);
            }
        }
        if (anyIban && IBAN_SHAPE.matcher(haystack).find()) {
            found.add("something shaped like an IBAN");
        }
        return found;
    }

    @Test
    void looksLikeIbanFindsTheShapesAndLeavesOrdinaryTextAlone() {
        for (String held : List.of("NL51XMPL0000000001", "NL51 XMPL 0000 0000 01", "nl51xmpl0000000001", "AccountNL51XMPL0000000001",
                "Pay NL10SHOP0000000101 now", "/accounts/NL10SHOP0000000101")) {
            assertThat(NotificationService.looksLikeIban(held)).as(held).isTrue();
        }
        for (String clean : List.of("Budget Groceries 2026-11 is over", "Example Telecom", "1,234.56", "AB12CDEFGHIJKLMNO", "ab12 over then that", "",
                NotificationMessages.test().title(), NotificationMessages.test().text(), NotificationMessages.test().pagePath())) {
            assertThat(NotificationService.looksLikeIban(clean)).as(clean).isFalse();
        }
        assertThat(NotificationService.looksLikeIban(null)).isFalse();
        String decoy = "ß".repeat(60) + " AB12CDEFGHIJKLMNO ";
        assertThat(NotificationService.looksLikeIban(decoy + "NL51XMPL0000000001")).as("upper-casing lengthens the text").isTrue();
        assertThat(NotificationService.looksLikeIban(decoy)).isFalse();
    }

    @Test
    void everyKindHasAFixtureSoNoKindCanBeSentUnchecked() {
        for (NotificationKind kind : NotificationKind.values()) {
            assertThat(FIXTURES).as("a privacy fixture for " + kind + " (add one to FIXTURES)").containsKey(kind);
            assertThat(FIXTURES.get(kind).apply(false).kind()).as("the fixture builds its own kind").isEqualTo(kind);
        }
        assertThat(FIXTURES.keySet()).as("no fixture for a kind that is gone").containsExactlyInAnyOrder(NotificationKind.values());
    }

    @Test
    void withTheSwitchOffNoMessageHoldsAnAmountACounterpartyAFixedCostOrAnAccountNameAPersonOrAnIban() {
        FIXTURES.forEach((kind, build) -> {
            NotificationMessage message = build.apply(false);

            assertThat(leaks(message, MUST_NOT_HOLD_WHEN_OFF, true)).as(kind + " with the switch off").isEmpty();
        });
    }

    @Test
    void withTheSwitchOnNoMessageHoldsAPersonOrAnIban() {
        FIXTURES.forEach((kind, build) -> {
            NotificationMessage message = build.apply(true);

            assertThat(leaks(message, MUST_NEVER_HOLD, true)).as(kind + " with the switch on").isEmpty();
        });
    }

    @Test
    void aMoneyWarningWithAStalePartHoldsNoAmountEvenWithTheSwitchOnAndSaysTheFigureMayBeOutOfDate() {
        assertThat(STALE_FIXTURES.keySet()).containsExactlyInAnyOrder(NotificationKind.BUDGET_NEAR, NotificationKind.BUDGET_PASSED, NotificationKind.FREE_TO_SPEND_LOW,
                NotificationKind.BUSINESS_AVAILABLE_LOW, NotificationKind.FORECAST_LOW, NotificationKind.SPENDING_HIGH, NotificationKind.WEEKLY_SPENDING);
        STALE_FIXTURES.forEach((kind, build) -> {
            for (boolean include : new boolean[] {true, false}) {
                NotificationMessage message = build.apply(include);

                assertThat(leaks(message, MUST_NOT_HOLD_WHEN_OFF, true)).as(kind + " stale, switch " + include).isEmpty();
                assertThat(message.title() + message.text()).as(kind + " stale, switch " + include).doesNotContain("€").doesNotContain("2026-12-18");
                assertThat(message.text()).as(kind + " stale, switch " + include)
                        .endsWith("Some of the numbers behind this may be out of date; open the app to check.");
            }
        });
    }

    @Test
    void aMoneyWarningWithEveryPartFreshIsAsBeforeAndNeverHoldsTheStaleSentence() {
        FIXTURES.forEach((kind, build) -> {
            if (STALE_FIXTURES.containsKey(kind)) {
                assertThat(build.apply(true).text()).as(kind.name()).doesNotContain("out of date");
                assertThat(build.apply(false).text()).as(kind.name()).doesNotContain("out of date");
            }
        });
        assertThat(NotificationMessages.freeToSpendLow(Money.eur(-5000), true, false).text()).contains("It is -€50.00.");
    }

    @Test
    void theMoneyWarningsNameTheLabelAndTheEventWithTheSwitchOffAndAddOnlyTheAmountWithItOn() {
        NotificationMessage budget = NotificationMessages.budgetPassed("Going out", Money.eur(123456), false, false);
        NotificationMessage budgetWithAmount = NotificationMessages.budgetPassed("Going out", Money.eur(123456), true, false);
        NotificationMessage figure = NotificationMessages.freeToSpendLow(Money.eur(-5000), false, false);
        NotificationMessage figureWithAmount = NotificationMessages.freeToSpendLow(Money.eur(-5000), true, false);
        NotificationMessage threshold = NotificationMessages.freeToSpendLow(Money.eur(9999), false, false);
        NotificationMessage forecast = NotificationMessages.forecastLow(Money.eur(-5000), LocalDate.parse("2026-12-18"), false, false);
        NotificationMessage forecastWithAmount = NotificationMessages.forecastLow(Money.eur(-5000), LocalDate.parse("2026-12-18"), true, false);
        NotificationMessage line = NotificationMessages.forecastLow(Money.eur(9999), LocalDate.parse("2026-12-18"), false, false);

        assertThat(budget.title()).isEqualTo("Budget Going out passed its limit");
        assertThat(budget.pagePath()).isEqualTo("/budgets");
        assertThat(budgetWithAmount.text()).contains("It is over by €1,234.56.");
        assertThat(figure.title()).isEqualTo("Private free to spend is below zero");
        assertThat(threshold.title()).isEqualTo("Private free to spend is below your threshold");
        assertThat(figure.pagePath()).isEqualTo("/");
        assertThat(figure.text()).doesNotContain("50.00").doesNotContain("€");
        assertThat(figureWithAmount.text()).contains("It is -€50.00.");
        assertThat(forecast.title()).isEqualTo("The forecast goes below zero");
        assertThat(line.title()).isEqualTo("The forecast goes below the warning line");
        assertThat(forecast.pagePath()).isEqualTo("/forecast");
        assertThat(forecast.text()).doesNotContain("2026").doesNotContain("€");
        assertThat(forecastWithAmount.text()).contains("The lowest point is -€50.00 on 2026-12-18.");
        for (NotificationMessage message : List.of(budget, budgetWithAmount, figure, figureWithAmount, threshold, forecast, forecastWithAmount, line)) {
            assertThat(message.priority()).isEqualTo(4);
        }
    }

    @Test
    void theFixedCostAndGoalMessagesNameOnlyTheKindWithTheSwitchOffAndAddAmountsAndTheFixedCostNameWithItOn() {
        NotificationMessage price = NotificationMessages.fixedCostPriceChanged("Gym membership", "Corner Grocery", Money.eur(1500), Money.eur(1250), false);
        NotificationMessage priceOn = NotificationMessages.fixedCostPriceChanged("Gym membership", "Corner Grocery", Money.eur(1500), Money.eur(1250), true);
        NotificationMessage missing = NotificationMessages.fixedCostMissing("Gym membership", "Corner Grocery", LocalDate.parse("2026-11-05"), Money.eur(1250), false);
        NotificationMessage missingOn = NotificationMessages.fixedCostMissing("Gym membership", "Corner Grocery", LocalDate.parse("2026-11-05"), Money.eur(1250), true);
        NotificationMessage goal = NotificationMessages.goalUnderWater("Holiday", "Everyday current account", Money.eur(5000), false);
        NotificationMessage goalOn = NotificationMessages.goalUnderWater("Holiday", "Everyday current account", Money.eur(5000), true);

        assertThat(price.title()).isEqualTo("A fixed cost changed price");
        assertThat(price.pagePath()).isEqualTo("/fixed-costs");
        assertThat(price.text()).doesNotContain("Gym").doesNotContain("€");
        assertThat(priceOn.text()).contains("Gym membership was charged €15.00; you stored €12.50. The charge is from Corner Grocery.");
        assertThat(missing.title()).isEqualTo("A fixed cost did not arrive");
        assertThat(missing.text()).doesNotContain("Gym").doesNotContain("€").doesNotContain("2026");
        assertThat(missingOn.text()).contains("Gym membership was expected on 2026-11-05; you stored €12.50. It is expected from Corner Grocery.");
        assertThat(goal.title()).isEqualTo("Savings goal Holiday is under water");
        assertThat(goal.pagePath()).isEqualTo("/goals");
        assertThat(goal.text()).doesNotContain("€");
        assertThat(goalOn.text()).contains("It is short by €50.00. The account is Everyday current account.");
        for (NotificationMessage message : List.of(price, priceOn, missing, missingOn, goal, goalOn)) {
            assertThat(message.priority()).isEqualTo(4);
        }
    }

    @Test
    void theWeeklySpendingMessageSaysHowTheWeekWentAndOnlyWithTheSwitchOnHowMuch() {
        LocalDate to = LocalDate.parse("2026-11-28");
        NotificationMessage off = NotificationMessages.weeklySpending(SpendingSignals.Level.LESS, to, Money.eur(9_000), Money.eur(12_000), "Going out",
                Money.eur(2_500), COUNTERPARTY, false, false);
        NotificationMessage on = NotificationMessages.weeklySpending(SpendingSignals.Level.LESS, to, Money.eur(9_000), Money.eur(12_000), "Going out",
                Money.eur(2_500), COUNTERPARTY, true, false);
        NotificationMessage nothingAbove = NotificationMessages.weeklySpending(SpendingSignals.Level.USUAL, to, Money.eur(9_000), Money.eur(9_000), null, null, null,
                true, false);

        assertThat(off.title()).isEqualTo("Your week");
        assertThat(off.text()).isEqualTo("You spent less than usual in the seven days up to 2026-11-28. Furthest above usual: Going out.");
        assertThat(on.text()).isEqualTo("You spent less than usual in the seven days up to 2026-11-28. Everyday spending was €90.00, usually €120.00."
                + " Furthest above usual: Going out, by €25.00. Most of it went to " + COUNTERPARTY + ".");
        assertThat(nothingAbove.text()).isEqualTo("You spent about as much as usual in the seven days up to 2026-11-28. Everyday spending was €90.00, usually €90.00.");
        assertThat(off.pagePath()).isEqualTo("/");
    }

    @Test
    void withAStalePartTheWeekIsOnlyCalledMoreNeverLessOrAsUsual() {
        for (SpendingSignals.Level level : SpendingSignals.Level.values()) {
            NotificationMessage message = NotificationMessages.weeklySpending(level, LocalDate.parse("2026-11-28"), Money.eur(1), Money.eur(1), null, null, null, true, true);

            assertThat(message.text()).as(level.name()).startsWith(level == SpendingSignals.Level.MORE ? "You spent more than usual in the seven days up to 2026-11-28."
                    : "The seven days up to 2026-11-28 cannot be compared with a usual week yet.");
        }
    }

    @Test
    void theCheckItselfCatchesWhatItIsMeantToCatch() {
        NotificationMessage leaky = new NotificationMessage(NotificationKind.TEST, "Paid " + AMOUNT + " to " + COUNTERPARTY,
                "From " + OWN_IBAN + " by " + PERSON + " and NL99XMPL0000000009", 3, "/x");

        assertThat(leaks(leaky, MUST_NOT_HOLD_WHEN_OFF, true)).contains(AMOUNT, COUNTERPARTY, OWN_IBAN, PERSON, "something shaped like an IBAN");
        assertThat(leaks(leaky, MUST_NEVER_HOLD, true)).contains(OWN_IBAN, PERSON);
        assertThat(leaks(NotificationMessages.test(), MUST_NOT_HOLD_WHEN_OFF, true)).isEmpty();
    }

    @Test
    void theTestMessageIsTheOneTheSpecSaysAndLeadsToTheNotificationsSection() {
        NotificationMessage message = NotificationMessages.test();

        assertThat(message.kind()).isEqualTo(NotificationKind.TEST);
        assertThat(message.title()).isEqualTo("Test from the finances dashboard");
        assertThat(message.text()).isEqualTo("Notifications reach this device.");
        assertThat(message.priority()).isEqualTo(3);
        assertThat(message.pagePath()).isEqualTo("/settings/notifications");
    }

    // ----- limits

    @Test
    void aTitleOverOneHundredCharactersAndATextOverOneThousandAreCutToTheLimit() {
        NotificationMessage message = NotificationMessages.message(NotificationKind.TEST, "t".repeat(150), "x".repeat(1500), 3, "/x");

        assertThat(message.title().codePointCount(0, message.title().length())).isEqualTo(100);
        assertThat(message.title()).endsWith("…").startsWith("t".repeat(99));
        assertThat(message.text().codePointCount(0, message.text().length())).isEqualTo(1000);
        assertThat(message.text()).endsWith("…");
    }

    @Test
    void aTitleAndATextAtTheLimitAreKeptAsTheyAreAndACutNeverSplitsACharacter() {
        NotificationMessage exact = NotificationMessages.message(NotificationKind.TEST, "t".repeat(100), "x".repeat(1000), 3, "/x");
        String emoji = "😀";
        NotificationMessage wide = NotificationMessages.message(NotificationKind.TEST, emoji.repeat(150), emoji.repeat(1200), 3, "/x");

        assertThat(exact.title()).isEqualTo("t".repeat(100));
        assertThat(exact.text()).isEqualTo("x".repeat(1000));
        assertThat(wide.title()).isEqualTo(emoji.repeat(99) + "…");
        assertThat(wide.text()).isEqualTo(emoji.repeat(999) + "…");
    }

    @Test
    void aMessageThatIsStillTooLongOrMalformedCannotBeBuiltAtAll() {
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t".repeat(101), "x", 3, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x".repeat(1001), 3, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, " ", "x", 3, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x", 0, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x", 6, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x", 3, "settings")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x", 3, "/a b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(NotificationKind.TEST, "t", "x", 3, "/a\r\nInjected: yes")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationMessage(null, "t", "x", 3, "/x")).isInstanceOf(IllegalArgumentException.class);
    }
}
