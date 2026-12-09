package finances.web;

import finances.accounts.Transaction;
import finances.categories.Advance;
import finances.categories.AdvanceException.Reason;
import finances.categories.AdvanceService;
import finances.categories.Category;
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
            case CATEGORY_INVALID -> "error.writeoff.category";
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

    /** One written-off advance (issue #517): what was written off, into which category, and counted for which month (the booking month of the advance). */
    record WrittenOffRow(long advanceId, long transactionId, String person, String whatFor, String since, String amount, String category, String month) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /** What one person still owes in all (issue #520), with how many open advances that is. */
    record PersonRow(String person, String owed, int advances) {
    }

    /** The page: what is owed in all and per person, the open advances oldest first, the ones paid back in full, and what the figures rest on. */
    record Page(String owed, List<PersonRow> persons, List<Row> open, List<Row> repaid, List<WrittenOffRow> writtenOff, IncomeViews.Basis basis) {

        public boolean hasWrittenOff() {
            return !writtenOff.isEmpty();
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
        List<Row> repaid = advances.stream().filter(a -> !a.hasOpenRest() && !a.isWrittenOff()).map(AdvanceViews::row).toList();
        List<WrittenOffRow> writtenOff = advances.stream().filter(Advance::isWrittenOff).map(AdvanceViews::writtenOffRow).toList();
        List<PersonRow> persons = AdvanceService.totalsPerPerson(advances).stream()
                .map(p -> new PersonRow(p.person(), Money.eur(p.openCents()).format(), p.advances())).toList();
        return new Page(Money.eur(AdvanceService.totalOwed(advances)).format(), persons, open, repaid, writtenOff, basis);
    }

    private static WrittenOffRow writtenOffRow(Advance advance) {
        Advance.WriteOff off = advance.writeOff();
        return new WrittenOffRow(advance.id(), advance.transactionId(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(),
                advance.booked().toString(), Money.eur(off.amountCents()).format(), off.categoryName(), advance.booked().toString().substring(0, 7));
    }

    private static Row row(Advance advance) {
        String whatFor = advance.hasNote() ? advance.note() : advance.counterparty();
        return new Row(advance.id(), advance.transactionId(), advance.person(), whatFor, advance.booked().toString(), Money.eur(advance.openCents()).format(),
                Money.eur(advance.sizeCents()).format(), advance.partlyRepaid());
    }

    // ----- picking the incoming row from an advance (issue #519)

    /** One incoming row that could have paid the advance back. */
    record Candidate(long transactionId, String date, String counterparty, String description, String amount) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasDescription() {
            return !description.isBlank();
        }
    }

    /** The page of one open advance: who, what for, since when and what is open, and the rows to pick from. */
    record Pick(long advanceId, String person, String whatFor, String since, String open, List<Candidate> candidates) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }

        public boolean hasCandidates() {
            return !candidates.isEmpty();
        }
    }

    static Pick pick(Advance advance, List<AdvanceService.Candidate> candidates) {
        return new Pick(advance.id(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(), advance.booked().toString(),
                Money.eur(advance.openCents()).format(),
                candidates.stream().map(c -> new Candidate(c.transactionId(), c.booked().toString(), c.counterparty(), c.description(),
                        Money.eur(c.amountCents()).format())).toList());
    }

    // ----- writing off (issue #517)

    /** One category the open rest can be written off into. */
    record CategoryOption(long id, String name) {
    }

    /** The form of one open advance: what is open, the month it counts for, the categories to choose from, and why a save was refused ({@code error}, a message key). */
    record WriteOffForm(long advanceId, String person, String whatFor, String since, String month, String open, List<CategoryOption> categories, long chosen,
            String error) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }

        public boolean hasError() {
            return error != null;
        }

        public boolean hasCategories() {
            return !categories.isEmpty();
        }
    }

    /** The categories an open rest can go to: not archived, for private spending or for both. */
    static WriteOffForm writeOff(Advance advance, List<Category> categories, long chosen, String error) {
        List<CategoryOption> options = categories.stream().filter(c -> !c.archived() && c.appliesTo(finances.accounts.Scope.PRIVATE))
                .map(c -> new CategoryOption(c.id(), c.name())).toList();
        return new WriteOffForm(advance.id(), advance.person(), advance.hasNote() ? advance.note() : advance.counterparty(), advance.booked().toString(),
                advance.booked().toString().substring(0, 7), Money.eur(advance.openCents()).format(), options, chosen, error);
    }

    // ----- the transaction page of an incoming row

    /** What an incoming row pays back, one line per advance. */
    record LinkView(long transactionId, String person, String whatFor, String since, String amount) {

        public boolean hasWhatFor() {
            return whatFor != null && !whatFor.isBlank();
        }
    }

    /** The section of the transaction page: what the row pays back, or the offer to link it. {@code canLink}: there are open advances to link. */
    record PaybackSection(List<LinkView> links, boolean canLink, String leftOver) {

        /** Some of the row was not linked: it counts as it would without the link (issue #518). */
        public boolean hasLeftOver() {
            return leftOver != null;
        }

        public boolean linked() {
            return !links.isEmpty();
        }
    }

    /** Null when the row pays back nothing and cannot be linked (no section is shown). */
    static PaybackSection paybackSection(List<AdvanceService.Link> links, boolean canLink, long leftOverCents) {
        if (links.isEmpty() && !canLink) {
            return null;
        }
        return new PaybackSection(links.stream().map(AdvanceViews::link).toList(), canLink, leftOverCents > 0 ? Money.eur(leftOverCents).format() : null);
    }

    private static LinkView link(AdvanceService.Link link) {
        return new LinkView(link.advanceTransactionId(), link.person(), link.hasNote() ? link.note() : link.counterparty(), link.advanceBooked().toString(),
                Money.eur(link.amountCents()).format());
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
     * formatted difference it names; with a refusal of the row there are no rows to fill in.
     */
    record PaybackForm(long id, String date, String counterparty, String description, String amount, List<PaybackRow> rows, String error,
            String errorValue) {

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
     * The form: every open advance of {@code open} with what was typed ({@code typed}), else the amount this row already pays back, else empty. A
     * row that pays back nothing yet and was opened from an advance's page ({@code suggested}, 0 when none) starts with that advance filled in: the
     * smaller of what is open of it and this row's amount (issue #519).
     */
    static PaybackForm payback(Transaction t, List<Advance> open, List<AdvanceService.Link> links, List<AdvanceService.Entry> typed, String error,
            String errorValue, long suggested) {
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
            if (links.isEmpty() && suggested > 0) {
                open.stream().filter(a -> a.id() == suggested).findFirst()
                        .ifPresent(a -> filled.put(a.id(), CategoryViews.plain(Math.min(a.openCents(), t.amount().cents()))));
            }
        }
        List<PaybackRow> rows = open.stream()
                .map(a -> new PaybackRow(a.id(), a.person(), a.hasNote() ? a.note() : a.counterparty(), a.booked().toString(),
                        Money.eur(a.openCents()).format(), filled.getOrDefault(a.id(), "")))
                .toList();
        return new PaybackForm(t.id(), t.bookingDate().toString(), t.shownCounterparty(), t.shownDescription(), t.amount().format(), rows, error, errorValue);
    }
}
