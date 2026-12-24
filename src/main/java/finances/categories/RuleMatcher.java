package finances.categories;

import finances.accounts.Scope;
import finances.accounts.TransactionFilter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The matching of rules against one transaction: pure, no database (issue #88). Text is compared ignoring case and the
 * amount of white space; every part a rule sets must hold, and the first rule in position order wins.
 */
public final class RuleMatcher {

    private RuleMatcher() {
    }

    /**
     * What a rule looks at.
     *
     * @param counterparty the counterparty as shown (clean, or delivered while the row is not derived); may be null
     * @param description the description as shown
     * @param iban the clean IBAN of the counterparty, or the delivered one when there is no clean one; may be null
     * @param categoryHint the {@code category_hint} of a private expense from the bookkeeping tool; null for every other row (issue #171)
     */
    public record Subject(long accountId, Scope accountScope, long amountCents, String counterparty, String description, String iban,
            String categoryHint) {

        /** A subject that has no hint (a bank, CSV or manual row). */
        public Subject(long accountId, Scope accountScope, long amountCents, String counterparty, String description, String iban) {
            this(accountId, accountScope, amountCents, counterparty, description, iban, null);
        }
    }

    /** The first of the rules (already in position order) that matches, if any. */
    public static Optional<CategoryRule> firstMatch(List<CategoryRule> rules, Subject subject) {
        String counterparty = fold(subject.counterparty());
        String description = fold(subject.description());
        String iban = compact(subject.iban());
        String hint = fold(subject.categoryHint());
        for (CategoryRule rule : rules) {
            if (matches(rule, subject, counterparty, description, iban, hint)) {
                return Optional.of(rule);
            }
        }
        return Optional.empty();
    }

    public static boolean matches(CategoryRule rule, Subject subject) {
        return matches(rule, subject, fold(subject.counterparty()), fold(subject.description()), compact(subject.iban()), fold(subject.categoryHint()));
    }

    private static boolean matches(CategoryRule rule, Subject subject, String counterparty, String description, String iban, String hint) {
        if (rule.categoryScope() != null && rule.categoryScope() != subject.accountScope()) {
            return false;
        }
        if (rule.accountId() != null && rule.accountId() != subject.accountId()) {
            return false;
        }
        if (rule.scope() != null && rule.scope() != subject.accountScope()) {
            return false;
        }
        if (rule.direction() == TransactionFilter.Direction.IN && subject.amountCents() <= 0) {
            return false;
        }
        if (rule.direction() == TransactionFilter.Direction.OUT && subject.amountCents() >= 0) {
            return false;
        }
        if (rule.counterparty() != null && !counterparty.contains(fold(rule.counterparty()))) {
            return false;
        }
        if (rule.counterpartyIban() != null && !compact(rule.counterpartyIban()).equals(iban)) {
            return false;
        }
        // The hint is a label of the bookkeeping tool: it must be equal (not contained), and a row without one never matches (issue #171).
        if (rule.categoryHint() != null && !fold(rule.categoryHint()).equals(hint)) {
            return false;
        }
        if (rule.descriptionWords() != null) {
            for (String word : fold(rule.descriptionWords()).split(" ")) {
                if (!word.isEmpty() && !description.contains(word)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether a rule limited to an account can never match it, because the scope the rule is limited to, or the scope of its category, is not
     * the scope of that account (issue #359). A rule with no account limit never contradicts: its scope limit just makes it apply elsewhere.
     */
    public static boolean contradicts(CategoryRule rule, Scope accountScope) {
        return rule.accountId() != null
                && ((rule.scope() != null && rule.scope() != accountScope) || (rule.categoryScope() != null && rule.categoryScope() != accountScope));
    }

    private static final Pattern WHITE_SPACE = Pattern.compile("\\s+");

    /** Lower case, white space collapsed and trimmed; never null. */
    static String fold(String text) {
        return text == null ? "" : WHITE_SPACE.matcher(text.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /** An IBAN without spaces, in upper case; never null. */
    static String compact(String iban) {
        return iban == null ? "" : WHITE_SPACE.matcher(iban).replaceAll("").toUpperCase(Locale.ROOT);
    }
}
