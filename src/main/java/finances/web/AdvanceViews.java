package finances.web;

import finances.accounts.Transaction;
import finances.categories.Advance;
import finances.categories.AdvanceException.Reason;
import finances.categories.AdvanceService;
import finances.money.Money;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the Advances page and the form that links a repayment show (issue #156). Texts are message keys in the templates; a name, a note and a
 * counterparty are data and are only ever shown. A view never adds or compares amounts: the total owed and every open rest come from
 * {@link AdvanceService}.
 */
final class AdvanceViews {

    private AdvanceViews() {
    }

    /** The message key that says why linking was refused. */
    static String errorKey(Reason reason) {
        return switch (reason) {
            case NOT_FOUND -> "error.payback.not_found";
            case NOT_A_REPAYMENT -> "error.payback.not_incoming";
            case OWN_ACCOUNT -> "error.payback.own_account";
            case HAS_SPLIT -> "error.payback.has_split";
            case HAS_INCOME_LINK -> "error.payback.has_income_link";
            case NOTHING_FILLED -> "error.payback.nothing_filled";
            case AMOUNT_INVALID -> "error.payback.amount_invalid";
            case UNKNOWN_ADVANCE -> "error.payback.unknown_advance";
            case DUPLICATE_ADVANCE -> "error.payback.duplicate";
            case MORE_THAN_OPEN -> "error.payback.more_than_open";
            case SUM_OVER -> "error.payback.sum_over";
            case WRITTEN_OFF -> "error.payback.written_off";
            case ALREADY_WRITTEN_OFF -> "error.writeoff.already";
            case CATEGORY_INVALID -> "error.writeoff.category";
        };
    }

    /** The message key of a plain notice that says why this row cannot pay back an advance (a GET saves nothing, so it is no error), or null. */
    static String refusedKey(Reason reason) {
        return switch (reason) {
            case NOT_A_REPAYMENT -> "payback.refused.not_incoming";
            case OWN_ACCOUNT -> "payback.refused.own_account";
            case HAS_SPLIT -> "payback.refused.has_split";
            case HAS_INCOME_LINK -> "payback.refused.has_income_link";
            default -> null;
        };
    }

    // ----- the Advances page

    /**
     * One advance in a list. {@code whatFor} is the part's note, else the shown counterparty of the transaction (null when there is neither).
     * {@code of} is the whole amount and is shown only when {@code partly}: some of it was paid back and some is still owed.
     */
    record Row(long advanceId, long transactionId, String person, String whatFor, String since, String open, String of, boolean partly) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /** One written-off advance (issue #517): what counts as the owner's spending now, and the category it counts in. */
    record WrittenOffRow(long advanceId, long transactionId, String person, String whatFor, String since, String amount, String category) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /** What one person owes (issue #520): the sum of their open advances and how many advances that is. */
    record Person(String person, String owed, int advances) {
    }

    /** The page: what is owed in all, the open advances oldest first, the ones paid back in full, and what the figures rest on. */
    record Page(String owed, List<Person> people, List<Row> open, List<Row> repaid, List<WrittenOffRow> writtenOff, IncomeViews.Basis basis) {

        public boolean hasWrittenOff() {
            return !writtenOff.isEmpty();
        }

        public boolean hasPeople() {
            return !people.isEmpty();
        }

        public boolean hasOpen() {
            return !open.isEmpty();
        }

        public boolean hasRepaid() {
            return !repaid.isEmpty();
        }

        public boolean hasBasis() {
            return basis != null;
        }
    }

    static Page page(List<Advance> advances, IncomeViews.Basis basis) {
        List<Row> open = advances.stream().filter(Advance::hasOpenRest).map(AdvanceViews::row).toList();
        List<Row> repaid = advances.stream().filter(a -> !a.hasOpenRest() && !a.hasWriteOff()).map(AdvanceViews::row).toList();
        List<WrittenOffRow> writtenOff = advances.stream().filter(Advance::hasWriteOff).map(AdvanceViews::writtenOffRow).toList();
        List<Person> people = AdvanceService.totalsPerPerson(advances).stream()
                .map(p -> new Person(p.person(), Money.ofCents(p.openCents()).format(), p.advances())).toList();
        return new Page(Money.ofCents(AdvanceService.totalOwed(advances)).format(), people, open, repaid, writtenOff, basis);
    }

    private static WrittenOffRow writtenOffRow(Advance advance) {
        return new WrittenOffRow(advance.id(), advance.transactionId(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(),
                DateText.longDate(advance.booked()), Money.ofCents(advance.writeOff().cents()).format(), advance.writeOff().categoryName());
    }

    private static Row row(Advance advance) {
        String whatFor = advance.hasNote() ? advance.note() : advance.counterparty();
        return new Row(advance.id(), advance.transactionId(), advance.person(), whatFor, DateText.longDate(advance.booked()), Money.ofCents(advance.openCents()).format(),
                Money.ofCents(advance.sizeCents()).format(), advance.partlyRepaid());
    }

    // ----- writing off (issue #517)

    /** The form that writes one open advance off: the categories a private row can have, and why the last try was refused ({@code error}, a message key). */
    record WriteOffForm(long advanceId, String person, String whatFor, String since, String open, List<CategoryViews.Option> categories, String error) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }

        public boolean hasError() {
            return error != null;
        }

        /** The id of the field the refusal belongs to (issue #764), or null; the page marks it and the box on top links to it. */
        public String errorField() {
            return FieldErrors.field("write-off", error);
        }
    }

    static WriteOffForm writeOffForm(Advance advance, List<CategoryViews.Option> categories, String error) {
        return new WriteOffForm(advance.id(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(), DateText.longDate(advance.booked()),
                Money.ofCents(advance.openCents()).format(), categories, error);
    }

    // ----- the picker of the incoming transaction (issue #519)

    /** One incoming row to pick; {@code description} may be empty. */
    record CandidateRow(long transactionId, String date, String counterparty, String description, String amount) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }
    }

    /** The page that lists the incoming rows to pick for one open advance. */
    record Picker(long advanceId, String person, String whatFor, String since, String open, List<CandidateRow> rows) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }

        public boolean hasRows() {
            return !rows.isEmpty();
        }
    }

    static Picker picker(Advance advance, List<AdvanceService.Candidate> candidates) {
        return new Picker(advance.id(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(), DateText.longDate(advance.booked()),
                Money.ofCents(advance.openCents()).format(),
                candidates.stream().map(c -> new CandidateRow(c.transactionId(), DateText.longDate(c.booked()), c.counterparty(),
                        c.description() == null ? "" : c.description(), AmountText.signed(Money.ofCents(c.amountCents())))).toList());
    }

    // ----- the transaction page of an incoming row

    /** What an incoming row pays back, one line per advance. */
    record LinkView(long transactionId, String person, String whatFor, String since, String amount) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /** The section of the transaction page: what the row pays back, or the offer to link it. {@code canLink}: there are open advances to link. */
    record PaybackSection(List<LinkView> links, boolean canLink, String rest) {

        /** Some of the money is not linked to an advance (issue #518): it counts as it would without the link. */
        public boolean hasRest() {
            return rest != null;
        }

        public boolean linked() {
            return !links.isEmpty();
        }
    }

    /** Null when the row pays back nothing and cannot be linked (no section is shown). */
    static PaybackSection paybackSection(List<AdvanceService.Link> links, boolean canLink, long restCents) {
        if (links.isEmpty() && !canLink) {
            return null;
        }
        return new PaybackSection(links.stream().map(AdvanceViews::link).toList(), canLink,
                !links.isEmpty() && restCents > 0 ? Money.ofCents(restCents).format() : null);
    }

    private static LinkView link(AdvanceService.Link link) {
        return new LinkView(link.advanceTransactionId(), link.person(), link.hasNote() ? link.note() : link.counterparty(), DateText.longDate(link.advanceBooked()),
                Money.ofCents(link.amountCents()).format());
    }

    // ----- the form

    /** One open advance in the form with the amount typed for it (empty when none). */
    record PaybackRow(long advanceId, String person, String whatFor, String since, String open, String typed) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /**
     * The form of one incoming transaction. {@code error} is the message key of why a save (or the row itself) was refused and {@code errorValue} the
     * formatted difference it names; with a refusal of the row there are no rows to fill in. {@code amount} is signed ({@code incoming}: the green
     * cue), {@code most} is the plain figure for the sentence, {@code refused} the message key of why the row cannot pay back (a notice, not an error).
     */
    record PaybackForm(long id, String date, String counterparty, String description, String amount, boolean incoming, String most, List<PaybackRow> rows,
            String error, String errorValue, String errorField, String refused) {

        public boolean hasRefused() {
            return refused != null;
        }

        public boolean hasError() {
            return error != null;
        }

        public boolean hasRows() {
            return !rows.isEmpty();
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }
    }

    /**
     * The form: every open advance of {@code open} with what was typed ({@code typed}), else the amount this row already pays back, else empty.
     * {@code errorAdvance} is the advance whose amount was refused (issue #708): its amount field is marked, by the row it has on this page; null,
     * or an advance that has no row here, marks nothing.
     */
    static PaybackForm payback(Transaction t, List<Advance> open, List<AdvanceService.Link> links, List<AdvanceService.Entry> typed, String error,
            String errorValue, Long preferred, Long errorAdvance, String refused) {
        Map<Long, String> filled = new HashMap<>();
        if (typed != null) {
            typed.forEach(entry -> {
                try {
                    filled.put(Long.parseLong(entry.advance()), entry.amount());
                } catch (NumberFormatException e) {
                    // an advance that is not a number has no row to fill in
                }
            });
        } else {
            links.forEach(link -> filled.put(link.advanceId(), CategoryViews.plain(link.amountCents())));
            // Coming from the Advances page (issue #519): the advance the owner started from is filled in with what it can take of this money.
            if (links.isEmpty() && preferred != null) {
                open.stream().filter(a -> a.id() == preferred)
                        .forEach(a -> filled.put(a.id(), CategoryViews.plain(Math.min(a.openCents(), t.amount().cents()))));
            }
        }
        List<PaybackRow> rows = open.stream()
                .map(a -> new PaybackRow(a.id(), a.person(), a.hasNote() ? a.note() : a.counterparty(), DateText.longDate(a.booked()),
                        Money.ofCents(a.openCents()).format(), filled.getOrDefault(a.id(), "")))
                .toList();
        String errorField = null;
        for (int i = 0; i < rows.size() && errorAdvance != null; i++) {
            if (rows.get(i).advanceId() == errorAdvance) {
                errorField = "amount-" + (i + 1);
            }
        }
        return new PaybackForm(t.id(), DateText.longDate(t.bookingDate()), t.shownCounterparty(), t.shownDescription(), AmountText.signed(t.amount()),
                t.amount().cents() > 0, t.amount().format(), rows, error, errorValue, errorField, refused);
    }
}
