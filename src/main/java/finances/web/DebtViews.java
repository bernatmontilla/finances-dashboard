package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.DebtKind;
import finances.accounts.DebtLender;
import finances.accounts.DebtLink;
import finances.accounts.DebtProposal;
import finances.accounts.DebtTerms;
import finances.money.DebtSchedule;
import finances.money.DebtSchedule.Balance;
import finances.money.DebtSchedule.Projection;
import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * What the page of a debt account shows (issue #125): the figures of {@link DebtSchedule} as message keys and text. Nothing is added or
 * compared here; the rules are in the money package. Every figure that comes from the calculation names the date of the balance it
 * starts from (hard rule 9); the page adds the stale mark to each line.
 *
 * @param kindKey the message key of the kind of debt, null until one is chosen
 * @param kindCode the code of the kind (empty until one is chosen)
 * @param terms the terms, newest first
 * @param lines the figures, in the order they are shown
 * @param lender what the owner entered as the lender (blank fields when none)
 * @param proposals the payments suggested for confirming (issue #287), newest first, at most {@link #SHOWN_PROPOSALS}
 * @param olderProposals how many more suggestions are not shown
 * @param links the confirmed payments, newest first
 * @param dismissed the suggestions the owner dismissed for this debt (issue #560), newest first, which can be asked about again
 */
public record DebtViews(String kindKey, String kindCode, String kindHintKey, List<TermsRow> terms, List<Line> lines, LenderRow lender,
        List<ProposalRow> proposals, int olderProposals, List<LinkRow> links, List<ProposalRow> dismissed) {

    /**
     * The fixed cost that stands for the monthly payment (issue #288), with the amount it has. {@code termsAmount} is the monthly payment the
     * terms have in force now when that differs from it (null when they agree): the fixed cost does not follow the terms, the owner changes both.
     */
    public record FixedCostLink(long id, String name, String amount, String termsAmount) {

        public boolean differs() {
            return termsAmount != null;
        }
    }

    /** How many suggestions the page lists; the rest is a count. */
    static final int SHOWN_PROPOSALS = 12;

    /** How many assumed months the page names; the rest is a count. */
    static final int SHOWN_ASSUMED = 12;

    /**
     * @param key a message key; {@code a} to {@code d} its arguments, whatever the message does not use is ignored
     * @param aged a figure from a balance: the page shows the stale mark next to it when that balance is stale
     */
    public record Line(String key, String a, String b, String c, String d, boolean aged) {

        static Line of(String key, String... args) {
            return new Line(key, args.length > 0 ? args[0] : "", args.length > 1 ? args[1] : "", args.length > 2 ? args[2] : "",
                    args.length > 3 ? args[3] : "", true);
        }

        /** A line that says what is missing or explains: no figure, so no age. */
        static Line plain(String key, String... args) {
            Line line = of(key, args);
            return new Line(line.key, line.a, line.b, line.c, line.d, false);
        }
    }

    public record LenderRow(String name, String iban, boolean set) {
    }

    public record ProposalRow(long id, String date, String account, String amount) {
    }

    public record LinkRow(long id, String date, String account, String amount) {
    }

    /** @param payment the monthly payment with its currency; empty for a pause */
    public record TermsRow(long id, String from, String rate, String payment, boolean pause) {
    }

    static DebtViews of(DebtKind kind, List<DebtTerms> terms, List<BalanceEntry> days, LocalDate today, DebtLender lender, List<DebtProposal> proposals,
            List<DebtLink> links) {
        return of(kind, terms, days, today, lender, proposals, links, List.of());
    }

    static DebtViews of(DebtKind kind, List<DebtTerms> terms, List<BalanceEntry> days, LocalDate today, DebtLender lender, List<DebtProposal> proposals,
            List<DebtLink> links, List<DebtProposal> dismissed) {
        List<TermsRow> rows = terms.reversed().stream()
                .map(t -> new TermsRow(t.id(), DateText.longDate(t.appliesFrom()), t.typedRate(), t.isPause() ? "" : t.payment().format(), t.isPause()))
                .toList();
        List<Line> lines = new ArrayList<>();
        if (days.isEmpty()) {
            lines.add(Line.plain("debt.noBalance"));
        }
        if (terms.isEmpty()) {
            lines.add(Line.plain("debt.noTerms"));
        }
        if (!days.isEmpty()) {
            BalanceEntry newest = days.getLast();
            lines.add(Line.of("debt.owed", newest.amount().format(), DateText.longDate(newest.date())));
            if (!terms.isEmpty()) {
                figures(lines, terms, days, today, links.stream().map(l -> new DebtSchedule.Paid(l.bookingDate(), l.amount().cents())).toList());
            }
        }
        LenderRow lenderRow = lender == null ? new LenderRow("", "", false)
                : new LenderRow(lender.counterpartyName() == null ? "" : lender.counterpartyName(), lender.counterpartyIban() == null ? "" : lender.counterpartyIban(), true);
        List<ProposalRow> shown = proposals.stream().limit(SHOWN_PROPOSALS)
                .map(p -> new ProposalRow(p.transactionId(), DateText.shortDate(p.bookingDate(), today), p.accountName(), p.amount().format())).toList();
        List<LinkRow> linkRows = links.stream()
                .map(l -> new LinkRow(l.transactionId(), DateText.shortDate(l.bookingDate(), today), l.accountName(), l.amount().format())).toList();
        return new DebtViews(kind == null ? null : "debt.kind." + kind.code(), kind == null ? "" : kind.code(),
                kind == null ? null : kind == DebtKind.STUDENT ? "debt.kind.hintStudent" : "debt.kind.hintGeneral", rows, lines, lenderRow, shown,
                Math.max(0, proposals.size() - SHOWN_PROPOSALS), linkRows,
                dismissed.stream().map(p -> new ProposalRow(p.transactionId(), DateText.shortDate(p.bookingDate(), today), p.accountName(), p.amount().format())).toList());
    }

    private static void figures(List<Line> lines, List<DebtTerms> terms, List<BalanceEntry> days, LocalDate today, List<DebtSchedule.Paid> paid) {
        List<DebtSchedule.Terms> plainTerms = terms.stream()
                .map(t -> new DebtSchedule.Terms(t.appliesFrom(), t.rateThousandths(), t.payment().cents())).toList();
        List<Balance> balances = days.stream().map(e -> new Balance(e.date(), e.amount().cents())).toList();
        Balance newest = balances.getLast();
        String on = DateText.longDate(newest.day());

        if (!paid.isEmpty()) {
            calculated(lines, balances, plainTerms, paid, today);
        }

        DebtSchedule.difference(balances, plainTerms, paid).ifPresent(d -> {
            if (d.tooLarge()) {
                lines.add(Line.plain("debt.difference.tooLarge"));
            } else if (d.cents() == 0) {
                lines.add(Line.of("debt.difference.none", on));
            } else {
                lines.add(Line.of("debt.difference", d.cents() > 0 ? "+" + Money.ofCents(d.cents()).format() : "\u2212" + Money.ofCents(-d.cents()).format(), on)); // U+2212: no line break after it
            }
        });

        for (int year : new int[] {today.getYear(), today.getYear() - 1}) {
            DebtSchedule.interestInYear(balances, plainTerms, year, today, paid).ifPresentOrElse(y -> {
                if (y.tooLarge()) {
                    lines.add(Line.plain("debt.interest.tooLarge", Integer.toString(year)));
                } else if (y.from().getMonthValue() == 1) {
                    lines.add(Line.of("debt.interest.year", Integer.toString(year), Money.ofCents(y.cents()).format(), on));
                } else {
                    lines.add(Line.of("debt.interest.yearFrom", Integer.toString(year), Money.ofCents(y.cents()).format(), on, DateText.monthAndYear(y.from())));
                }
            }, () -> lines.add(Line.plain("debt.interest.none", Integer.toString(year))));
        }

        Projection projection = DebtSchedule.project(newest, plainTerms, today);
        switch (projection.outcome()) {
            case PAID_OFF -> {
                lines.add(Line.of("debt.payoff", DateText.monthAndYear(YearMonth.from(projection.payoff())), on));
                lines.add(Line.of("debt.toPay", Money.ofCents(projection.interestToPay()).format(), on));
            }
            case ALREADY_PAID -> lines.add(Line.of("debt.payoff.paid", on));
            case TOO_LONG -> lines.add(Line.of("debt.payoff.tooLong", on));
            case DOES_NOT_COVER -> lines.add(Line.of("debt.payoff.doesNotCover", on));
            case PAUSED_NO_END -> lines.add(Line.of("debt.payoff.pausedNoEnd", on));
            case TOO_LARGE -> lines.add(Line.plain("debt.payoff.tooLarge"));
            case NO_TERMS -> lines.add(Line.plain("debt.noTerms"));
        }
        lines.add(Line.plain(paid.isEmpty() ? "debt.interest.note" : "debt.interest.noteLinked"));
    }

    /**
     * The balance for today and the months that took the payment of the terms (issue #287). The lender's balance above it stays the
     * figure that counts; this one is worked out from it and the payments the owner linked, so it carries the same stale mark.
     */
    private static void calculated(List<Line> lines, List<Balance> balances, List<DebtSchedule.Terms> terms, List<DebtSchedule.Paid> paid, LocalDate today) {
        String on = DateText.longDate(balances.getLast().day());
        DebtSchedule.balanceToday(balances, terms, paid, today).ifPresentOrElse(t -> {
            if (t.tooLarge()) {
                lines.add(Line.plain("debt.calculated.tooLarge"));
            } else {
                lines.add(Line.of("debt.calculated", Money.ofCents(t.cents()).format(), on, DateText.longDate(t.newestPaid())));
            }
        }, () -> lines.add(Line.plain("debt.calculated.none", on)));
        List<YearMonth> assumed = DebtSchedule.assumedMonths(balances, terms, paid, today);
        if (!assumed.isEmpty()) {
            int earlier = Math.max(0, assumed.size() - SHOWN_ASSUMED);
            String named = String.join(", ", assumed.subList(earlier, assumed.size()).stream().map(DateText::monthAndYear).toList());
            lines.add(earlier == 0 ? Line.plain("debt.assumed", named) : Line.plain("debt.assumedMore", named, Integer.toString(earlier)));
        }
    }
}
