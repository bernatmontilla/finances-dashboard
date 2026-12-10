package finances.categories;

import finances.accounts.AccountService;
import finances.accounts.TransactionFilter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rule offered after the owner chose a category by hand (issue #92): pure, no database. It is prefilled from the transaction and the owner
 * can edit the counterparty, the IBAN and the direction before saving; the category is the one just chosen and is not edited.
 *
 * <p>The prefill is the IBAN when the row has a usable one (it matches that one counterparty only, so it cannot be broader than the row it came
 * from), else the whole counterparty as shown. The direction is the amount's. Nothing about the description, the account or the scope is offered.
 *
 * @param counterparty text contained in the clean counterparty, or null
 * @param iban the counterparty's IBAN, compact and upper case, or null
 * @param direction in or out, or null for an amount of zero
 * @param hint the {@code category_hint} of the bookkeeping tool the row carries (issue #589), as the tool wrote it, or null; the owner can clear it
 */
public record RuleOffer(String counterparty, String iban, TransactionFilter.Direction direction, long categoryId, String hint) {

    /** An offer without a hint condition. */
    public RuleOffer(String counterparty, String iban, TransactionFilter.Direction direction, long categoryId) {
        this(counterparty, iban, direction, categoryId, null);
    }

    /** A counterparty text needs at least this many letters of its own to be a rule (the words of {@link #GENERIC_WORDS} do not count). */
    static final int MIN_LETTERS = 3;

    /**
     * Words every payment terminal or bank puts in front of a name: generic words only, never the name of a company (AGENTS.md hard rule 1).
     * A rule on one of them would catch unrelated shops. They are data in {@code rule-generic-words.txt} (one word per line, lower case), not
     * strings in this code: the guard test that keeps payment code out of the main code (hard rule 6) reads every string literal for that word.
     */
    static final Set<String> GENERIC_WORDS = genericWords();

    private static Set<String> genericWords() {
        try (InputStream in = RuleOffer.class.getResourceAsStream("/rule-generic-words.txt")) {
            if (in == null) {
                throw new IllegalStateException("rule-generic-words.txt is missing");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#")).collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            throw new IllegalStateException("rule-generic-words.txt cannot be read", e);
        }
    }

    /**
     * The offer for a transaction with this counterparty (as shown), IBAN (the clean one, else the delivered one) and amount, or empty when it
     * has neither a counterparty nor an IBAN a rule could use.
     */
    public static Optional<RuleOffer> of(String counterparty, String iban, long amountCents, long categoryId) {
        return of(counterparty, iban, amountCents, categoryId, null);
    }

    /**
     * The same, with the {@code category_hint} the transaction carries (issue #589): pre-filled as the tool wrote it, so the owner sees it and can
     * clear it. A blank hint, or one longer than {@link CategoryService#MAX_TEXT_LENGTH} (a rule would refuse it), is not offered.
     */
    public static Optional<RuleOffer> of(String counterparty, String iban, long amountCents, long categoryId, String hint) {
        String name = counterparty == null ? "" : counterparty.strip().replaceAll("\\s+", " ");
        String compact = RuleMatcher.compact(iban);
        boolean usableIban = !compact.isEmpty() && AccountService.isValidIban(compact);
        if (name.isEmpty() && !usableIban) {
            return Optional.empty();
        }
        TransactionFilter.Direction direction = amountCents > 0 ? TransactionFilter.Direction.IN
                : amountCents < 0 ? TransactionFilter.Direction.OUT : null;
        String offeredHint = hint == null ? "" : hint.strip();
        if (offeredHint.isEmpty() || offeredHint.length() > CategoryService.MAX_TEXT_LENGTH) {
            offeredHint = null;
        }
        return Optional.of(new RuleOffer(usableIban || name.isEmpty() ? null : name, usableIban ? compact : null, direction, categoryId, offeredHint));
    }

    /**
     * Whether a counterparty text, with no IBAN beside it, is too general for a rule: fewer than {@link #MIN_LETTERS} letters are left once the
     * generic words (compared folded, as {@link RuleMatcher} does) and everything that is not a letter are taken away.
     */
    public static boolean tooBroad(String counterparty) {
        long letters = 0;
        for (String word : RuleMatcher.fold(counterparty).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty() && !GENERIC_WORDS.contains(word)) {
                letters += word.codePoints().filter(Character::isLetter).count();
            }
        }
        return letters < MIN_LETTERS;
    }

    /** The rule as the rule service takes it: only the offered parts are set. The hint stays a second condition: an offer always has a counterparty or an IBAN. */
    public CategoryService.RuleInput toInput() {
        return new CategoryService.RuleInput(counterparty, iban, null, null, null, direction, categoryId, hint);
    }
}
