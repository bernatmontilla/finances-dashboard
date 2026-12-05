package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Scope;
import finances.accounts.TransactionFilter;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The matching of rules, without a database or Spring. Fictional data only. */
class RuleMatcherTest {

    private static final long PRIVATE_ACCOUNT = 1;
    private static final long BUSINESS_ACCOUNT = 3;

    private static RuleMatcher.Subject subject(long cents, String counterparty, String description, String iban) {
        return new RuleMatcher.Subject(PRIVATE_ACCOUNT, Scope.PRIVATE, cents, counterparty, description, iban);
    }

    private static CategoryRule rule(long id, int position, String counterparty, String iban, String words, Long account, Scope scope,
            TransactionFilter.Direction direction, long category, Scope categoryScope) {
        return new CategoryRule(id, position, counterparty, iban, words, account, scope, direction, category, categoryScope);
    }

    private static CategoryRule byCounterparty(long id, int position, String text, long category) {
        return rule(id, position, text, null, null, null, null, null, category, null);
    }

    private static boolean matches(CategoryRule rule, RuleMatcher.Subject subject) {
        return RuleMatcher.matches(rule, subject);
    }

    @Test
    void counterpartyContainmentIgnoresCaseAndSpacing() {
        CategoryRule rule = byCounterparty(1, 1, "corner  grocery", 10);

        assertThat(matches(rule, subject(-100, "Corner Grocery", "x", null))).isTrue();
        assertThat(matches(rule, subject(-100, "THE CORNER GROCERY 12", "x", null))).isTrue();
        assertThat(matches(rule, subject(-100, "Example Gym", "x", null))).isFalse();
        assertThat(matches(rule, subject(-100, null, "Corner Grocery", null))).isFalse();
    }

    @Test
    void anIbanRuleMatchesTheSameIbanWhateverTheSpacingAndCase() {
        CategoryRule rule = rule(1, 1, null, "nl10 shop 0000 0001 01", null, null, null, null, 10, null);

        assertThat(matches(rule, subject(-100, "x", "x", "NL10SHOP0000000101"))).isTrue();
        assertThat(matches(rule, subject(-100, "x", "x", "NL80SHOP0000000102"))).isFalse();
        assertThat(matches(rule, subject(-100, "x", "x", null))).isFalse();
    }

    @Test
    void descriptionWordsMatchInAnyOrderAndAMissingWordFails() {
        CategoryRule rule = rule(1, 1, null, null, "invoice  rent", null, null, null, 10, null);

        assertThat(matches(rule, subject(-100, "x", "Rent for October, invoice 12", null))).isTrue();
        assertThat(matches(rule, subject(-100, "x", "invoice 12", null))).isFalse();
    }

    @Test
    void everyPartThatIsSetMustHold() {
        CategoryRule rule = rule(1, 1, "grocery", null, "weekly", null, null, null, 10, null);

        assertThat(matches(rule, subject(-100, "Corner Grocery", "weekly shop", null))).isTrue();
        assertThat(matches(rule, subject(-100, "Corner Grocery", "monthly shop", null))).isFalse();
        assertThat(matches(rule, subject(-100, "Example Gym", "weekly shop", null))).isFalse();
    }

    @Test
    void theAccountScopeAndDirectionLimitsEachExcludeARow() {
        CategoryRule onBusinessAccount = rule(1, 1, "x", null, null, BUSINESS_ACCOUNT, null, null, 10, null);
        CategoryRule onBusinessScope = rule(2, 2, "x", null, null, null, Scope.BUSINESS, null, 10, null);
        CategoryRule incoming = rule(3, 3, "x", null, null, null, null, TransactionFilter.Direction.IN, 10, null);
        CategoryRule outgoing = rule(4, 4, "x", null, null, null, null, TransactionFilter.Direction.OUT, 10, null);
        RuleMatcher.Subject spending = subject(-100, "x", "x", null);

        assertThat(matches(onBusinessAccount, spending)).isFalse();
        assertThat(matches(onBusinessAccount, new RuleMatcher.Subject(BUSINESS_ACCOUNT, Scope.BUSINESS, -100, "x", "x", null))).isTrue();
        assertThat(matches(onBusinessScope, spending)).isFalse();
        assertThat(matches(incoming, spending)).isFalse();
        assertThat(matches(incoming, subject(100, "x", "x", null))).isTrue();
        assertThat(matches(outgoing, spending)).isTrue();
        assertThat(matches(outgoing, subject(100, "x", "x", null))).isFalse();
    }

    @Test
    void anAmountOfZeroMatchesNeitherDirection() {
        CategoryRule incoming = rule(1, 1, "x", null, null, null, null, TransactionFilter.Direction.IN, 10, null);
        CategoryRule outgoing = rule(2, 2, "x", null, null, null, null, TransactionFilter.Direction.OUT, 10, null);

        assertThat(matches(incoming, subject(0, "x", "x", null))).isFalse();
        assertThat(matches(outgoing, subject(0, "x", "x", null))).isFalse();
    }

    @Test
    void aRuleForACategoryOfOneScopeNeverMatchesAnotherScope() {
        CategoryRule rule = rule(1, 1, "x", null, null, null, null, null, 10, Scope.BUSINESS);

        assertThat(matches(rule, subject(-100, "x", "x", null))).isFalse();
        assertThat(matches(rule, new RuleMatcher.Subject(BUSINESS_ACCOUNT, Scope.BUSINESS, -100, "x", "x", null))).isTrue();
    }

    @Test
    void ofTwoMatchingRulesTheFirstInTheOrderWins() {
        CategoryRule first = byCounterparty(5, 1, "grocery", 10);
        CategoryRule second = byCounterparty(6, 2, "corner", 20);

        assertThat(RuleMatcher.firstMatch(List.of(first, second), subject(-100, "Corner Grocery", "x", null))).contains(first);
        assertThat(RuleMatcher.firstMatch(List.of(second, first), subject(-100, "Corner Grocery", "x", null))).contains(second);
        assertThat(RuleMatcher.firstMatch(List.of(first, second), subject(-100, "Example Gym", "x", null))).isEmpty();
    }

    // ----- a rule that an account's new scope leaves in contradiction (issue #359)

    @Test
    void aRuleLimitedToAnAccountContradictsWhenItsScopeLimitOrItsCategoryIsOfTheOtherScope() {
        assertThat(RuleMatcher.contradicts(rule(1, 1, "x", null, null, PRIVATE_ACCOUNT, Scope.PRIVATE, null, 10, null), Scope.BUSINESS)).isTrue();
        assertThat(RuleMatcher.contradicts(rule(1, 1, "x", null, null, PRIVATE_ACCOUNT, null, null, 10, Scope.PRIVATE), Scope.BUSINESS)).isTrue();
    }

    @Test
    void aRuleWithoutAnAccountLimitABothScopesCategoryOrFittingLimitsNeverContradicts() {
        assertThat(RuleMatcher.contradicts(rule(1, 1, "x", null, null, null, Scope.PRIVATE, null, 10, null), Scope.BUSINESS)).isFalse();
        assertThat(RuleMatcher.contradicts(rule(1, 1, "x", null, null, PRIVATE_ACCOUNT, null, null, 10, null), Scope.BUSINESS)).isFalse();
        assertThat(RuleMatcher.contradicts(rule(1, 1, "x", null, null, PRIVATE_ACCOUNT, Scope.BUSINESS, null, 10, Scope.BUSINESS), Scope.BUSINESS)).isFalse();
    }

    // ----- the bookkeeping category_hint (issue #171)

    private static RuleMatcher.Subject withHint(String counterparty, String hint) {
        return new RuleMatcher.Subject(PRIVATE_ACCOUNT, Scope.PRIVATE, -100, counterparty, "x", null, hint);
    }

    private static CategoryRule hintRule(String counterparty, String hint) {
        return new CategoryRule(1, 1, counterparty, null, null, null, null, null, 10, null, hint);
    }

    @Test
    void aHintMustEqualTheRulesHintIgnoringCaseAndSpacing() {
        CategoryRule rule = hintRule("Corner Grocery", "groceries");

        assertThat(matches(rule, withHint("Corner Grocery", "Groceries "))).isTrue();
        assertThat(matches(rule, withHint("Corner Grocery", "  GROCERIES"))).isTrue();
    }

    @Test
    void aHintDoesNotMatchPartiallyWhenTheSubjectHasNoneOrAnotherCounterpartyApplies() {
        CategoryRule rule = hintRule("Corner Grocery", "groceries");

        assertThat(matches(rule, withHint("Corner Grocery", "grocery"))).isFalse();
        assertThat(matches(rule, withHint("Corner Grocery", "groceries and more"))).isFalse();
        assertThat(matches(rule, withHint("Corner Grocery", null))).isFalse();
        assertThat(matches(rule, subject(-100, "Corner Grocery", "x", null))).isFalse();
        assertThat(matches(rule, withHint("Example Gym", "groceries"))).isFalse();
    }

    @Test
    void aRuleWithoutAHintMatchesWhateverTheSubjectsHint() {
        CategoryRule rule = byCounterparty(1, 1, "corner grocery", 10);

        assertThat(matches(rule, withHint("Corner Grocery", "household"))).isTrue();
        assertThat(matches(rule, withHint("Corner Grocery", null))).isTrue();
    }
}
