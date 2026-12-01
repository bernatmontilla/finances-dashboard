package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.DebtKind;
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
 */
public record DebtViews(String kindKey, String kindCode, String kindHintKey, List<TermsRow> terms, List<Line> lines) {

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

    /** @param payment the monthly payment with its currency; empty for a pause */
    public record TermsRow(long id, String from, String rate, String payment, boolean pause) {
    }

    static DebtViews of(DebtKind kind, List<DebtTerms> terms, List<BalanceEntry> days, LocalDate today) {
        List<TermsRow> rows = terms.reversed().stream()
                .map(t -> new TermsRow(t.id(), t.appliesFrom().toString(), t.rateText(), t.isPause() ? "" : t.payment().format(), t.isPause()))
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
            lines.add(Line.of("debt.owed", newest.amount().format(), newest.date().toString()));
            if (!terms.isEmpty()) {
                figures(lines, terms, days, today);
            }
        }
        return new DebtViews(kind == null ? null : "debt.kind." + kind.code(), kind == null ? "" : kind.code(),
                kind == null ? null : kind == DebtKind.STUDENT ? "debt.kind.hintStudent" : "debt.kind.hintGeneral", rows, lines);
    }

    private static void figures(List<Line> lines, List<DebtTerms> terms, List<BalanceEntry> days, LocalDate today) {
        List<DebtSchedule.Terms> plainTerms = terms.stream()
                .map(t -> new DebtSchedule.Terms(t.appliesFrom(), t.rateThousandths(), t.payment().cents())).toList();
        List<Balance> balances = days.stream().map(e -> new Balance(e.date(), e.amount().cents())).toList();
        Balance newest = balances.getLast();
        String on = newest.day().toString();

        DebtSchedule.difference(balances, plainTerms).ifPresent(d -> {
            if (d.tooLarge()) {
                lines.add(Line.plain("debt.difference.tooLarge"));
            } else if (d.cents() == 0) {
                lines.add(Line.of("debt.difference.none", on));
            } else {
                lines.add(Line.of("debt.difference", d.cents() > 0 ? "+" + Money.eur(d.cents()).format() : "\u2212" + Money.eur(-d.cents()).format(), on)); // U+2212: no line break after it
            }
        });

        for (int year : new int[] {today.getYear(), today.getYear() - 1}) {
            DebtSchedule.interestInYear(balances, plainTerms, year, today).ifPresentOrElse(y -> {
                if (y.tooLarge()) {
                    lines.add(Line.plain("debt.interest.tooLarge", Integer.toString(year)));
                } else if (y.from().getMonthValue() == 1) {
                    lines.add(Line.of("debt.interest.year", Integer.toString(year), Money.eur(y.cents()).format(), on));
                } else {
                    lines.add(Line.of("debt.interest.yearFrom", Integer.toString(year), Money.eur(y.cents()).format(), on, y.from().toString()));
                }
            }, () -> lines.add(Line.plain("debt.interest.none", Integer.toString(year))));
        }

        Projection projection = DebtSchedule.project(newest, plainTerms, today);
        switch (projection.outcome()) {
            case PAID_OFF -> {
                lines.add(Line.of("debt.payoff", YearMonth.from(projection.payoff()).toString(), on));
                lines.add(Line.of("debt.toPay", Money.eur(projection.interestToPay()).format(), on));
            }
            case ALREADY_PAID -> lines.add(Line.of("debt.payoff.paid", on));
            case TOO_LONG -> lines.add(Line.of("debt.payoff.tooLong", on));
            case DOES_NOT_COVER -> lines.add(Line.of("debt.payoff.doesNotCover", on));
            case PAUSED_NO_END -> lines.add(Line.of("debt.payoff.pausedNoEnd", on));
            case TOO_LARGE -> lines.add(Line.plain("debt.payoff.tooLarge"));
            case NO_TERMS -> lines.add(Line.plain("debt.noTerms"));
        }
        lines.add(Line.plain("debt.interest.note"));
    }
}
