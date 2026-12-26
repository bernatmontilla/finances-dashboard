package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.categories.Advance;
import finances.categories.ApplyPreview;
import finances.categories.Assignment;
import finances.categories.Category;
import finances.categories.CategoryColour;
import finances.categories.CategoryException;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.RuleMatcher;
import finances.categories.RuleOffer;
import finances.categories.Split;
import finances.categories.SplitParts;
import finances.categories.ShopKinds;
import finances.categories.Suggestions;
import finances.money.Money;
import finances.money.Regional;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What the categories and rules pages show (issue #88): texts are message keys in the templates; the rule's own texts are data and
 * are only ever shown, never put into a key. A page never decides which rule matches or what a number is.
 */
final class CategoryViews {

    private CategoryViews() {
    }

    /** The message key that says why a category or rule action was refused. */
    static String errorKey(CategoryException e) {
        String field = e.field() == null ? "" : "." + e.field();
        return switch (e.reason()) {
            case IN_USE -> "error.category.in_use";
            case NAME_REQUIRED -> "error.category.name_required";
            case NAME_TOO_LONG -> "error.category.name_too_long";
            case NAME_TAKEN -> "error.category.name_taken";
            case ARCHIVED -> "error.category.archived";
            case SCOPE_CONFLICT -> "error.category.scope_conflict" + (field.equals(".account") || field.equals(".scope") ? field : "");
            case SAME_CATEGORY -> "error.category.same_category";
            case NO_MATCH_FIELD -> "error.rule.no_match_field";
            case TEXT_TOO_LONG -> "error.rule.text_too_long" + (field.equals(".words") ? ".words" : field.equals(".hint") ? ".hint" : ".counterparty");
            case TRANSFER -> "error.category.transfer";
            case BUDGET_CURRENT -> "error.category.budget_current";
            case BUDGET_HISTORY -> "error.category.budget_history";
            case IBAN_INVALID -> "error.rule.iban_invalid";
            case UNKNOWN_ACCOUNT -> "error.rule.unknown_account";
            case UNKNOWN_CATEGORY -> "error.rule.unknown_category";
            case NOT_FOUND -> "error.category.not_found";
            case TOO_BROAD -> "error.rule.too_broad";
            case NOT_MATCHING_SOURCE -> "error.rule.not_matching_source";
            case NOT_SKIPPABLE -> "error.review.not_skippable";
            case NOTHING_CHOSEN -> "error.review.nothing_chosen";
            case TOO_MANY_CHOSEN -> "error.review.too_many_chosen";
            case NOT_SAME_COUNTERPARTY -> "error.review.not_same_counterparty";
            case SPLIT_TOO_FEW -> "error.split.too_few";
            case SPLIT_TOO_MANY -> "error.split.too_many";
            case SPLIT_NEGATIVE_AMOUNT -> "error.split.negative_amount";
            case SPLIT_AMOUNT_INVALID -> "error.split.amount_invalid";
            case SPLIT_PART_ZERO -> "error.split.part_zero";
            case SPLIT_AMOUNT_MISSING -> "error.split.amount_missing";
            case SPLIT_REMAINDER_ZERO -> "error.split.remainder_zero";
            case SPLIT_REMAINDER_NEGATIVE -> "error.split.remainder_negative";
            case SPLIT_SUM_SHORT -> "error.split.sum_short";
            case SPLIT_SUM_OVER -> "error.split.sum_over";
            case SPLIT_TRANSACTION_ZERO -> "error.split.transaction_zero";
            case SPLIT_NOTE_TOO_LONG -> "error.split.note_too_long";
            case SPLIT_PART_BOTH -> "error.split.part_both";
            case ADVANCE_PERSON_TOO_LONG -> "error.split.person_too_long";
            case ADVANCE_NOT_ALLOWED -> "error.split.advance_not_allowed";
            case ADVANCE_SETTLED -> "error.split.advance_settled";
            case REPAYMENT -> "error.split.payback";
        };
    }

    // ----- how a transaction got its category (lists and the transaction page)

    /**
     * The category of a transaction and how it was set: {@code how} is {@code hand}, {@code handNone} ("no category" by hand), {@code rule}, {@code filed} (automatically), {@code split} or {@code none}, the end of a
     * message key. A split has no category of its own (issue #99): {@code splitReview} says its amount changed since it was made.
     */
    record Label(Long categoryId, String name, boolean archived, String how, Long ruleId, boolean splitReview) {

        public boolean bySplit() {
            return "split".equals(how);
        }

        public boolean hasCategory() {
            return name != null;
        }

        public boolean byRule() {
            return "rule".equals(how);
        }

        public boolean filed() {
            return "filed".equals(how);
        }

        public boolean hasRule() {
            return ruleId != null;
        }

        public String howKey() {
            return "category.how." + how;
        }

        /** The colour class (`cat-1` … `cat-8`) of the category's dot, or null when there is no category to colour (none, none by hand, a split). */
        public String colourClass() {
            return hasCategory() && categoryId != null ? CategoryColour.cssClass(categoryId) : null;
        }
    }

    static Label label(Assignment assignment) {
        if (assignment != null && assignment.isSplit()) {
            return new Label(null, null, false, "split", null, assignment.splitNeedsReview());
        }
        if (assignment != null && assignment.how() == Assignment.How.NONE_BY_HAND) {
            return new Label(null, null, false, "handNone", null, false);
        }
        if (assignment == null || !assignment.has()) {
            return new Label(null, null, false, "none", null, false);
        }
        String how = switch (assignment.how()) {
            case HAND -> "hand";
            case FILED -> "filed";
            default -> "rule";
        };
        return new Label(assignment.categoryId(), assignment.categoryName(), assignment.archived(), how, assignment.ruleId(), false);
    }

    // ----- a rule, in words

    /** One piece of a rule's summary: a message key and its value, like the chips of the transaction filters. */
    record Part(String key, String value) {
    }

    /** The parts of a rule in words, in the order they are tried: what it matches, then what narrows it. */
    static List<Part> parts(CategoryRule rule, Function<Long, String> accountName) {
        List<Part> parts = new ArrayList<>();
        if (rule.counterparty() != null) {
            parts.add(new Part("rule.part.counterparty", rule.counterparty()));
        }
        if (rule.counterpartyIban() != null) {
            parts.add(new Part("rule.part.iban", rule.counterpartyIban()));
        }
        if (rule.descriptionWords() != null) {
            parts.add(new Part("rule.part.words", rule.descriptionWords()));
        }
        if (rule.categoryHint() != null) {
            parts.add(new Part("rule.part.hint", rule.categoryHint()));
        }
        if (rule.accountId() != null) {
            parts.add(new Part("rule.part.account", accountName.apply(rule.accountId())));
        }
        if (rule.scope() != null) {
            parts.add(new Part("rule.part.scope." + rule.scope().code(), ""));
        }
        if (rule.direction() != null) {
            parts.add(new Part("rule.part." + (rule.direction() == TransactionFilter.Direction.IN ? "in" : "out"), ""));
        }
        return parts;
    }

    // ----- the categories page

    record CategoryRow(long id, String name, String scopeKey, boolean archived, long transactions, long rules, long byHand, long byRule, long bySplit,
            long fixedCosts, boolean canDelete, boolean canArchive) {

        /** The colour class of the category's dot (issue #302). */
        public String colourClass() {
            return CategoryColour.cssClass(id);
        }

        public boolean hasRules() {
            return rules > 0;
        }

        public boolean hasSplits() {
            return bySplit > 0;
        }

        public boolean hasFixedCosts() {
            return fixedCosts > 0;
        }
    }

    static List<CategoryRow> categoryRows(List<Category> categories, CategoryService service) {
        Map<Long, Long> transactions = service.rowsPerCategory();
        return categories.stream().map(c -> {
            CategoryService.Usage usage = service.usage(c.id());
            return new CategoryRow(c.id(), c.name(), scopeKey(c.scope()), c.archived(), transactions.getOrDefault(c.id(), 0L), usage.rules(), usage.byHand(), usage.byRule(),
                    usage.bySplit(), usage.fixedCosts(), usage.unused() && service.budgetRows(c.id()) == 0, usage.rules() == 0 && !service.hasBudgetNow(c.id()));
        }).toList();
    }

    /** The message key of a category's scope: private, business or both. */
    static String scopeKey(Scope scope) {
        return scope == null ? "category.scope.both" : "scope." + scope.code();
    }

    // ----- the choice of a category (the transaction page, the filter, a rule)

    record Option(long id, String name, boolean archived, boolean selected) {
    }

    /** The categories a transaction of this account scope can be given by hand: active ones that fit, and the current one even if archived. */
    static List<Option> optionsFor(List<Category> categories, Scope accountScope, Long current) {
        return categories.stream()
                .filter(c -> c.appliesTo(accountScope) && (!c.archived() || (current != null && c.id() == current)))
                .map(c -> new Option(c.id(), c.name(), c.archived(), current != null && c.id() == current))
                .toList();
    }

    /** Every category, archived ones marked: for the filter of the transactions page, which also lists history. */
    static List<Option> filterOptions(List<Category> categories, String selected) {
        return categories.stream().map(c -> new Option(c.id(), c.name(), c.archived(), String.valueOf(c.id()).equals(selected))).toList();
    }

    /** The categories a rule can set: active ones. */
    static List<Option> ruleOptions(List<Category> categories, String selected) {
        return categories.stream().filter(c -> !c.archived())
                .map(c -> new Option(c.id(), c.name(), false, String.valueOf(c.id()).equals(selected))).toList();
    }

    // ----- the rules page

    record RuleRow(long id, int number, List<Part> parts, long categoryId, String categoryName, boolean first, boolean last,
            boolean contradicts) {

        /** The colour class of the dot of the category the rule sets (issue #302). */
        public String colourClass() {
            return CategoryColour.cssClass(categoryId);
        }
    }

    /** One rule the clear-limits page lists (issue #537): its parts, with the account it is limited to, and the category it sets. */
    record ClearLimitRow(long id, List<Part> parts, String categoryName) {
    }

    static List<RuleRow> ruleRows(List<CategoryRule> rules, Map<Long, String> categoryNames, Function<Long, String> accountName,
            Function<Long, Scope> accountScope) {
        List<RuleRow> rows = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            CategoryRule rule = rules.get(i);
            rows.add(new RuleRow(rule.id(), i + 1, parts(rule, accountName), rule.categoryId(), categoryNames.getOrDefault(rule.categoryId(), ""), i == 0,
                    i == rules.size() - 1, rule.accountId() != null && accountScope.apply(rule.accountId()) != null
                            && RuleMatcher.contradicts(rule, accountScope.apply(rule.accountId()))));
        }
        return rows;
    }

    static Map<Long, String> categoryNames(List<Category> categories) {
        return categories.stream().collect(Collectors.toMap(Category::id, Category::name));
    }

    static Function<Long, Scope> accountScopes(List<Account> accounts) {
        Map<Long, Scope> scopes = accounts.stream().collect(Collectors.toMap(Account::id, Account::scope));
        return scopes::get;
    }

    static Function<Long, String> accountNames(List<Account> accounts) {
        Map<Long, String> names = accounts.stream().collect(Collectors.toMap(Account::id, Account::name));
        return id -> names.getOrDefault(id, "#" + id);
    }

    // ----- the form of a rule

    /** What the rule form posted, as typed (stripped, never null): it goes back into the form when something is refused. */
    record RuleForm(String counterparty, String iban, String words, String account, String scope, String direction, String category,
            String hint) {

        static final RuleForm EMPTY = new RuleForm("", "", "", "", "", "", "", "");

        /** A form without the bookkeeping hint (issue #171). */
        RuleForm(String counterparty, String iban, String words, String account, String scope, String direction, String category) {
            this(counterparty, iban, words, account, scope, direction, category, "");
        }

        RuleForm {
            counterparty = tidy(counterparty);
            iban = tidy(iban);
            words = tidy(words);
            account = tidy(account);
            scope = tidy(scope);
            direction = tidy(direction);
            category = tidy(category);
            hint = tidy(hint);
        }

        static RuleForm of(CategoryRule rule) {
            return new RuleForm(rule.counterparty() == null ? "" : rule.counterparty(), rule.counterpartyIban() == null ? "" : rule.counterpartyIban(),
                    rule.descriptionWords() == null ? "" : rule.descriptionWords(), rule.accountId() == null ? "" : String.valueOf(rule.accountId()),
                    rule.scope() == null ? "" : rule.scope().code(),
                    rule.direction() == null ? "" : rule.direction() == TransactionFilter.Direction.IN ? "in" : "out",
                    String.valueOf(rule.categoryId()), rule.categoryHint() == null ? "" : rule.categoryHint());
        }

        private static String tidy(String text) {
            return text == null ? "" : text.strip();
        }
    }

    /** The rule read from the form, or the message key of what could not be read. */
    record ParsedRule(CategoryService.RuleInput input, String error) {

        boolean valid() {
            return error == null;
        }
    }

    static ParsedRule parseRule(RuleForm form) {
        Long account = null;
        if (!form.account().isEmpty()) {
            try {
                account = Long.parseLong(form.account());
            } catch (NumberFormatException e) {
                return new ParsedRule(null, "error.rule.unknown_account");
            }
        }
        Scope scope = null;
        if (!form.scope().isEmpty()) {
            try {
                scope = Scope.parse(form.scope());
            } catch (AccountException e) {
                return new ParsedRule(null, "error.category.scope_conflict.scope");
            }
        }
        TransactionFilter.Direction direction = null;
        if (form.direction().equals("in")) {
            direction = TransactionFilter.Direction.IN;
        } else if (form.direction().equals("out")) {
            direction = TransactionFilter.Direction.OUT;
        } else if (!form.direction().isEmpty()) {
            return new ParsedRule(null, "error.rule.direction");
        }
        long category;
        try {
            category = Long.parseLong(form.category());
        } catch (NumberFormatException e) {
            return new ParsedRule(null, "error.rule.unknown_category");
        }
        return new ParsedRule(new CategoryService.RuleInput(form.counterparty(), form.iban(), form.words(), account, scope, direction, category, form.hint()), null);
    }

    // ----- the review inbox and the rule offered after a correction (issue #92)

    /** One transaction of the review inbox: what to recognise it by, and the categories it can be given (active ones that fit its account). */
    record InboxRow(long id, String date, String accountName, String counterparty, String description, String amount, boolean incoming,
            List<Option> options, SuggestionView suggestion, String digits, long groupCount) {

        /** The link to the group page is offered when the counterparty has at least one other row in the inbox (issue #263). */
        public boolean showSeveral() {
            return groupCount >= 2;
        }

        public boolean hasSuggestion() {
            return suggestion != null;
        }

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        /** The description is too long for the row: it is cut off and opens to the whole text (issue #109). */
        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }
    }

    /** {@code digits}: the ids of the categories the keys 1, 2, … stand for on this row, comma separated (issue #403); the script reads them, no text. */
    static InboxRow inboxRow(Transaction t, List<Category> categories, Scope accountScope, Suggestions.Suggestion suggestion, List<Category> digits,
            long groupCount, LocalDate today) {
        return new InboxRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(), t.shownDescription(), AmountText.signed(t.amount()),
                TransactionViews.isIncoming(t.amount()), optionsFor(categories, accountScope, null), suggestion == null ? null : suggestionView(suggestion),
                digits.stream().map(c -> String.valueOf(c.id())).collect(Collectors.joining(",")), groupCount);
    }

    // ----- To do: the one-at-a-time view and its tabs (issue #725)

    /** A category button of the card: its id, its name and its colour class (the dot is never the only sign, the name is text). */
    record Pill(long id, String name, String colour) {
    }

    /**
     * The inbox row the card shows. {@code at} is its 0-based position in the inbox order, {@code number} what the progress says ({@code at + 1} of
     * {@code total}). {@code digits}: the ids of the category buttons in the order of the keys 1 to 6, comma separated; the script reads them, no text.
     * A transfer between own accounts has no suggestion and no buttons.
     */
    record OneView(long id, int at, int number, long total, String date, String accountName, String counterparty, String description, String amount,
            boolean incoming, boolean transfer, SuggestionView suggestion, List<Pill> pills, List<Option> options, String digits) {

        public boolean hasSuggestion() {
            return suggestion != null;
        }

        public boolean hasPills() {
            return !pills.isEmpty();
        }

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }

        public int next() {
            return at + 1;
        }
    }

    static OneView one(Transaction t, int at, long total, LocalDate today, List<Category> every, Scope accountScope, boolean transfer,
            Suggestions.Suggestion suggestion, List<Category> buttons) {
        List<Pill> pills = transfer ? List.of() : pills(buttons);
        return new OneView(t.id(), at, at + 1, total, DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(),
                t.shownDescription(), AmountText.signed(t.amount()), TransactionViews.isIncoming(t.amount()), transfer,
                transfer || suggestion == null ? null : suggestionView(suggestion), pills, optionsFor(every, accountScope, null),
                pills.stream().map(p -> String.valueOf(p.id())).collect(Collectors.joining(",")));
    }

    /** One line of "Up next" (issue #742): an inbox row after the current one, a link to its place on the card. */
    record UpNextRow(long id, int at, String counterparty, String description, String date, String amount, boolean incoming) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }
    }

    static UpNextRow upNext(Transaction t, int at, LocalDate today) {
        return new UpNextRow(t.id(), at, t.shownCounterparty(), t.shownDescription(), DateText.shortDate(t.bookingDate(), today),
                AmountText.signed(t.amount()), TransactionViews.isIncoming(t.amount()));
    }

    /** How many payments filed automatically To do lists; the rest is one link away on the transactions page. */
    static final int FILED_SHOWN = 5;
    /** How many other categories such a row offers as a button; with the link to every category a row has three actions. */
    static final int FILED_PILLS = 2;

    /** A payment that was filed automatically, under which category, and the other categories one tap moves it to. */
    record FiledRow(long id, String counterparty, String date, String amount, String category, String colour, List<Pill> pills) {
    }

    static FiledRow filed(Transaction t, Assignment assignment, List<Category> others, LocalDate today) {
        return new FiledRow(t.id(), t.shownCounterparty(), DateText.shortDate(t.bookingDate(), today), AmountText.signed(t.amount()),
                assignment.categoryName(), CategoryColour.cssClass(assignment.categoryId()), pills(others));
    }

    static List<Pill> pills(List<Category> categories) {
        return categories.stream().map(c -> new Pill(c.id(), c.name(), CategoryColour.cssClass(c.id()))).toList();
    }

    /** A category in the dialog of the transactions list: {@code scope} is the only scope it fits, null for both; the script hides what a row cannot have. */
    record PickPill(long id, String name, String colour, String scope) {
    }

    /** The dialog of the transactions list: the active categories in the order of their names, the value of "no category", and the list to go back to. */
    record PickView(List<PickPill> pills, String none, String back) {
    }

    static PickView pick(List<Category> categories, String none, String back) {
        return new PickView(categories.stream().filter(c -> !c.archived())
                .map(c -> new PickPill(c.id(), c.name(), CategoryColour.cssClass(c.id()), c.scope() == null ? null : c.scope().code())).toList(), none, back);
    }

    /** The transaction whose category was just changed from the list; {@code category} is null for "no category", {@code ruleHref} when there is no rule to offer. */
    record ChangedView(String who, String category, String ruleHref) {

        public boolean hasCategory() {
            return category != null;
        }
    }

    /** The group offered above the card: rows that look like transfers between own accounts, or several rows of one counterparty. */
    record QueueGroupView(boolean transfers, long count, String name, String href) {
    }

    /** One tab of To do: its id (the current one is compared by it), its name key, where it leads and how many things wait in it. */
    record TabView(String id, String labelKey, String href, long count) {
    }

    /**
     * The status line after an answer: what was done to which row, and whether a rule is offered for it (issue #725); a split or a transfer mark has
     * its own line (issue #744). {@code familiar}: later payments to this payee are filed automatically from now on.
     */
    record DoneLine(String counterparty, String what, boolean left, boolean offered, long id, boolean split, boolean transfer, boolean familiar) {

        DoneLine(String counterparty, String what, boolean left, boolean offered, long id, boolean split, boolean transfer) {
            this(counterparty, what, left, offered, id, split, transfer, false);
        }

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }
    }

    // ----- keyboard shortcuts of the inbox (issue #403)

    /** One digit of the help: the key and the category it picks. */
    record DigitView(int digit, String name, String colour) {
    }

    /** The digits of one scope that has a row on the page, in the order of the keys. */
    record ShortcutScope(String scopeKey, List<DigitView> digits) {

        public boolean hasDigits() {
            return !digits.isEmpty();
        }
    }

    static List<DigitView> digitViews(List<Category> top) {
        List<DigitView> views = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            views.add(new DigitView(i + 1, top.get(i).name(), CategoryColour.cssClass(top.get(i).id())));
        }
        return views;
    }

    // ----- category suggestions (issue #310)

    /**
     * A suggested category: its id, name, colour class and, when the row before it had another category, that one's name. For a shop the owner has no
     * earlier payment of, {@code whyKey} and {@code kindKey} say what it looks like and who says so; both null otherwise.
     */
    record SuggestionView(long categoryId, String name, String colour, String alsoName, String whyKey, String kindKey) {

        public boolean isGuess() {
            return whyKey != null;
        }

        public boolean hasAlso() {
            return alsoName != null;
        }
    }

    static SuggestionView suggestionView(Suggestions.Suggestion s) {
        return new SuggestionView(s.categoryId(), s.name(), CategoryColour.cssClass(s.categoryId()), s.alsoName(),
                s.guess() == null ? null : s.guess().basis() == ShopKinds.Basis.BANK ? "review.suggestion.bank" : "review.suggestion.name",
                s.guess() == null ? null : "shop.kind." + s.guess().kind());
    }

    /** One row of the page that asks to confirm accepting every suggestion: what was shown, and the pick that is posted back as {@code id:category}. */
    record AcceptRow(long id, String date, String accountName, String counterparty, String amount, boolean incoming, SuggestionView suggestion) {

        public String pick() {
            return id + ":" + suggestion.categoryId();
        }
    }

    record AcceptView(int page, List<AcceptRow> rows) {
    }

    static AcceptRow acceptRow(Transaction t, Suggestions.Suggestion suggestion, LocalDate today) {
        return new AcceptRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(), AmountText.signed(t.amount()),
                TransactionViews.isIncoming(t.amount()), suggestionView(suggestion));
    }

    // ----- several rows of one counterparty (issue #147)

    /** One row of the page of a counterparty: ticked when it is to get the category. */
    record GroupRow(long id, String date, String accountName, String description, String amount, boolean incoming, boolean checked) {

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }
    }

    /** The page of one counterparty: its rows (ticked as posted, or all), the categories of its scope and where to go back to. */
    record GroupView(long sourceId, String counterparty, boolean more, int page, List<GroupRow> rows, List<Option> options) {
    }

    /** {@code ticked} is the set of ids to show ticked, or null for every row. {@code selected} is the category chosen before, or null. */
    static GroupView group(CategoryService.CounterpartyGroup group, long sourceId, List<Transaction> rows, Set<Long> ticked,
            List<Category> categories, Long selected, int page, LocalDate today) {
        List<GroupRow> shown = rows.stream()
                .map(t -> new GroupRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownDescription(), AmountText.signed(t.amount()),
                        TransactionViews.isIncoming(t.amount()), ticked == null || ticked.contains(t.id())))
                .toList();
        return new GroupView(sourceId, group.counterparty(), group.more(), page, shown, optionsFor(categories, group.scope(), selected));
    }

    // ----- several rows of any counterparty (issue #260)

    /** One row of the page that sets one category on rows of different counterparties; {@code checked} only when it was posted ticked. */
    record SeveralRow(long id, String date, String accountName, String counterparty, String description, String amount, boolean incoming, boolean checked) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }
    }

    /** The categories that fit one scope that has a ticked-able row on the page. */
    record ScopeOptions(String scopeKey, List<Option> options) {
    }

    record SeveralView(int page, List<SeveralRow> rows, List<ScopeOptions> scopes) {
    }

    static SeveralView several(List<Transaction> rows, Map<Long, Scope> scopeOfAccount, Set<Long> ticked, List<Category> categories, Long selected, int page,
            LocalDate today) {
        List<SeveralRow> shown = rows.stream()
                .map(t -> new SeveralRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(), t.shownDescription(), AmountText.signed(t.amount()),
                        TransactionViews.isIncoming(t.amount()), ticked != null && ticked.contains(t.id())))
                .toList();
        List<ScopeOptions> scopes = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            if (rows.stream().anyMatch(t -> scopeOfAccount.get(t.accountId()) == scope)) {
                scopes.add(new ScopeOptions("scope." + scope.code(), optionsFor(categories, scope, selected)));
            }
        }
        return new SeveralView(page, shown, scopes);
    }

    /**
     * The offered rule as the form shows it: the transaction it comes from, the values as typed (the form is built from them again when something
     * is refused), what it would catch ({@code caught} is null when that could not be counted) and the message key of why it was refused.
     */
    record OfferView(long sourceId, String sourceDate, String sourceCounterparty, String sourceAmount, String counterparty, String iban,
            String direction, String category, String categoryName, Long caught, List<String> others, int page, String error, String hint) {

        /** Whether the form shows the hint field: only a rule from a row with a hint (issue #589), or a form that came back with one. */
        public boolean hasHint() {
            return hint != null && !hint.isBlank();
        }

        public boolean hasSourceCounterparty() {
            return sourceCounterparty != null && !sourceCounterparty.isBlank();
        }

        public boolean hasCaught() {
            return caught != null;
        }

        public boolean hasOthers() {
            return !others.isEmpty();
        }

        public boolean hasError() {
            return error != null;
        }

        /** The id of the field the refusal belongs to (issue #651), or null when it belongs to the form as a whole. */
        public String errorField() {
            return FieldErrors.field("offer", error);
        }
    }

    /** The form of an offered rule: the IBAN or the counterparty, the direction, the category and a bookkeeping hint when the row has one, nothing else. */
    static RuleForm offerForm(RuleOffer offer) {
        return new RuleForm(offer.counterparty(), offer.iban(), "", "", "",
                offer.direction() == null ? "" : offer.direction() == TransactionFilter.Direction.IN ? "in" : "out", String.valueOf(offer.categoryId()),
                offer.hint());
    }

    /** The offer for these values: counted, or with the reason it was refused and no count. Reads only. */
    static OfferView offer(CategoryService service, Transaction source, RuleForm form, int page, LocalDate today) {
        ParsedRule parsed = parseRule(form);
        if (!parsed.valid()) {
            return offerView(service, source, form, null, parsed.error(), page, today);
        }
        try {
            return offerView(service, source, form, service.countCaught(parsed.input(), source.id()), null, page, today);
        } catch (CategoryException e) {
            return offerView(service, source, form, null, errorKey(e), page, today);
        }
    }

    /** The same offer with the reason a save was refused. */
    static OfferView offerRefused(CategoryService service, Transaction source, RuleForm form, int page, String error, LocalDate today) {
        return offerView(service, source, form, null, error, page, today);
    }

    private static OfferView offerView(CategoryService service, Transaction source, RuleForm form, CategoryService.Caught caught, String error,
            int page, LocalDate today) {
        String name = "";
        for (Category category : service.categories()) {
            if (String.valueOf(category.id()).equals(form.category())) {
                name = category.name();
            }
        }
        return new OfferView(source.id(), DateText.shortDate(source.bookingDate(), today), source.shownCounterparty(), source.amount().format(), form.counterparty(),
                form.iban(), form.direction(), form.category(), name, caught == null ? null : caught.count(),
                caught == null ? List.of() : caught.counterparties(), page, error, form.hint());
    }

    // ----- splitting a transaction (issue #99)

    /** One row of a refusal that lists the hand choices a scope change would leave outside their scope (issue #358, #736): the date as a page shows it. */
    record OutOfScopeView(long transactionId, String date, String counterparty, List<String> categories, boolean split) {
    }

    static List<OutOfScopeView> outOfScope(List<CategoryService.OutOfScopeRow> rows, LocalDate today) {
        return rows.stream().map(r -> new OutOfScopeView(r.transactionId(), DateText.shortDate(r.bookingDate(), today), r.counterparty(), r.categories(),
                r.split())).toList();
    }

    /** The most rows the form shows and the fewest: parts are 2 to 10, and the form always offers one more than there are parts. */
    static final int MIN_ROWS = 3;

    /** One part of a split as the transaction page shows it. */
    record PartView(long categoryId, String name, boolean archived, String amount, boolean incoming, String note) {

        public boolean hasNote() {
            return note != null;
        }
    }

    /**
     * One part advanced for a person as the transaction page shows it (issue #156): what was advanced and what is still owed of it. {@code state} is
     * the end of a message key: {@code open}, {@code partly}, {@code repaid}, {@code writtenOff} (issue #517) or {@code notCounted} (the transaction is a transfer now or no longer reported).
     */
    record AdvanceView(String person, String amount, String note, String open, String state) {

        public boolean hasNote() {
            return note != null;
        }

        public String stateKey() {
            return "transaction.advance." + state;
        }
    }

    /** One part of a split without a category as the transaction page shows it (issue #258). */
    record NoCategoryPartView(String amount, boolean incoming, String note) {

        public boolean hasNote() {
            return note != null;
        }
    }

    /**
     * The split of a transaction as its page shows it: the parts, the parts without a category, the parts advanced for a person and, when its amount changed, what it was made for
     * and what it is now. {@code locked}: a repayment is linked to one of the advances, so the split cannot change until it is unlinked (issue #156).
     */
    record SplitView(List<PartView> parts, List<NoCategoryPartView> noCategory, List<AdvanceView> advances, boolean needsReview, String madeFor,
            String now, boolean locked) {

        public boolean hasParts() {
            return !parts.isEmpty();
        }

        public boolean hasNoCategory() {
            return !noCategory.isEmpty();
        }

        public boolean hasAdvances() {
            return !advances.isEmpty();
        }
    }

    static SplitView splitView(Split split, List<Advance> advances) {
        List<PartView> parts = split.parts().stream()
                .map(p -> new PartView(p.categoryId(), p.categoryName(), p.archived(), AmountText.signed(Money.ofCents(p.amountCents())),
                        TransactionViews.isIncoming(Money.ofCents(p.amountCents())), p.note()))
                .toList();
        Map<Long, Advance> byId = new HashMap<>();
        advances.forEach(a -> byId.put(a.id(), a));
        List<AdvanceView> advanced = split.advances().stream().map(a -> {
            Advance known = byId.get(a.id());
            String state = known == null || !known.counted() ? "notCounted" : known.hasWriteOff() ? "writtenOff"
                    : known.hasOpenRest() ? known.partlyRepaid() ? "partly" : "open" : "repaid";
            return new AdvanceView(a.person(), Money.ofCents(Math.abs(a.amountCents())).format(), a.note(),
                    known == null ? Money.ofCents(0).format() : Money.ofCents(known.hasWriteOff() ? known.writeOff().cents() : known.openCents()).format(), state);
        }).toList();
        boolean locked = advances.stream().anyMatch(a -> !a.settlements().isEmpty() || a.hasWriteOff());
        List<NoCategoryPartView> none = split.noCategory().stream()
                .map(n -> new NoCategoryPartView(AmountText.signed(Money.ofCents(n.amountCents())), TransactionViews.isIncoming(Money.ofCents(n.amountCents())), n.note()))
                .toList();
        return new SplitView(parts, none, advanced, split.needsReview(), Money.ofCents(split.madeForCents()).format(), Money.ofCents(split.currentCents()).format(),
                locked);
    }

    /** One row of the split form: what was typed (or the part it comes from), the name it is advanced for (issue #156) and the categories it can be given. */
    record SplitRow(int number, String person, String amount, String note, List<Option> options, boolean none) {

        /** The value of the "No category" choice (issue #258). */
        public String noneValue() {
            return SplitParts.NO_CATEGORY;
        }
    }

    /**
     * The split form. {@code error} is the message key of why a save was refused and {@code errorValue} the formatted difference it names (empty
     * when it names none). {@code nextRows} is the row count of the "More parts" link, or 0 when ten rows are shown.
     */
    record SplitForm(long id, String date, String counterparty, String description, String amount, boolean incoming, boolean canSplit,
            boolean existing, List<SplitRow> rows, int nextRows, String error, String errorValue, String errorField) {

        public boolean hasError() {
            return error != null;
        }

        public boolean hasMore() {
            return nextRows > 0;
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        /** The description is too long for the header (issue #222): it is cut off and opens to the whole text. */
        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }
    }

    /** What a form typed, as lists that go with each other by position; a list that is shorter counts as empty text. */
    record Typed(List<String> category, List<String> person, List<String> amount, List<String> note) {

        static final Typed NONE = new Typed(List.of(), List.of(), List.of(), List.of());

        Typed {
            category = category == null ? List.of() : category;
            person = person == null ? List.of() : person;
            amount = amount == null ? List.of() : amount;
            note = note == null ? List.of() : note;
        }

        int size() {
            return Math.max(Math.max(category.size(), person.size()), Math.max(amount.size(), note.size()));
        }

        private static String at(List<String> list, int i) {
            return i < list.size() && list.get(i) != null ? list.get(i) : "";
        }

        List<SplitParts.Row> rows() {
            List<SplitParts.Row> rows = new ArrayList<>();
            for (int i = 0; i < size(); i++) {
                rows.add(new SplitParts.Row(at(category, i), at(person, i), at(amount, i), at(note, i)));
            }
            return rows;
        }
    }

    /** An amount as typed into the form: the size in cents as {@code 12.34} ({@code 12,34} in a language with a decimal comma), no sign, no grouping, never a double. */
    static String plain(long cents) {
        long size = Math.abs(cents);
        long fraction = size % 100;
        return (size / 100) + String.valueOf(Regional.language().decimal()) + (fraction < 10 ? "0" : "") + fraction;
    }

    /** The rows of a stored split for the form: the parts with a category first, then the parts without one (issue #258), then the parts advanced for a person (issue #156). */
    private static List<SplitParts.Row> stored(Split split) {
        List<SplitParts.Row> rows = new ArrayList<>();
        split.parts().forEach(p -> rows.add(new SplitParts.Row(String.valueOf(p.categoryId()), "", plain(p.amountCents()), p.note() == null ? "" : p.note())));
        split.noCategory().forEach(n -> rows.add(new SplitParts.Row(SplitParts.NO_CATEGORY, "", plain(n.amountCents()), n.note() == null ? "" : n.note())));
        split.advances().forEach(a -> rows.add(new SplitParts.Row("", a.person(), plain(a.amountCents()), a.note() == null ? "" : a.note())));
        return rows;
    }

    /**
     * The id of the input a refusal of the split form is about (issue #708): the kind of field and the row as numbered on the page, e.g.
     * {@code amount-3}. Null for a refusal of the whole form (the sum, the number of rows, the transaction) and for a kind of field the form has no
     * input for.
     */
    static String splitErrorField(CategoryException e) {
        if (e.row() <= 0 || e.field() == null) {
            return null;
        }
        return switch (e.field()) {
            case "category", "person", "amount", "note" -> e.field() + "-" + e.row();
            default -> null;
        };
    }

    /**
     * The form for a transaction. What was typed is shown when there is any; else the parts of its split; else empty rows. The rows shown are
     * at least {@link #MIN_ROWS}, one more than the parts there are, at least {@code wanted} (the "More parts" link) and at most ten.
     */
    static SplitForm splitForm(Transaction t, Scope accountScope, List<Category> categories, Split split, Typed typed, int wanted, String error,
            String errorValue, String errorField, LocalDate today) {
        List<SplitParts.Row> rows = typed.size() > 0 ? typed.rows() : split == null ? List.of() : stored(split);
        int shown = Math.min(SplitParts.MAX_PARTS, Math.max(Math.max(MIN_ROWS, wanted), split != null && typed.size() == 0 ? rows.size() + 1 : rows.size()));
        List<SplitRow> out = new ArrayList<>();
        for (int i = 0; i < shown; i++) {
            SplitParts.Row row = i < rows.size() ? rows.get(i) : new SplitParts.Row("", "", "", "");
            Long current = null;
            try {
                current = row.category().isEmpty() ? null : Long.parseLong(row.category());
            } catch (NumberFormatException e) {
                current = null;
            }
            out.add(new SplitRow(i + 1, row.person(), row.amount(), row.note(), optionsFor(categories, accountScope, current),
                    row.category().equals(SplitParts.NO_CATEGORY) && row.person().isEmpty()));
        }
        return new SplitForm(t.id(), DateText.shortDate(t.bookingDate(), today), t.shownCounterparty(), t.shownDescription(), AmountText.signed(t.amount()),
                TransactionViews.isIncoming(t.amount()), !t.amount().isZero(), split != null, out, shown < SplitParts.MAX_PARTS ? shown + 1 : 0, error,
                errorValue, errorField);
    }

    // ----- applying the rules

    record PreviewView(long added, long changed, long removed, long otherRule, long keptByHand, long total, String fingerprint) {

        public boolean hasChanges() {
            return total > 0;
        }

        public boolean hasKept() {
            return keptByHand > 0;
        }
    }

    static PreviewView preview(ApplyPreview preview) {
        return new PreviewView(preview.added(), preview.changed(), preview.removed(), preview.otherRule(), preview.keptByHand(), preview.total(),
                preview.fingerprint());
    }
}
