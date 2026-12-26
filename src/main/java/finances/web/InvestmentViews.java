package finances.web;

import finances.accounts.BalanceEntry;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentFlowProposal;
import finances.accounts.InvestmentFlowRejection;
import finances.money.InvestmentResult;
import finances.money.Money;
import java.util.List;

/**
 * What the page of an investment account shows about the amount put in (issue #124): the figures of {@link InvestmentResult} as text
 * and message keys. Nothing is added or compared here; the rules are in the money package.
 *
 * @param valueDate the day of the newest value, null when there is none
 * @param putIn everything put in, null when there are no entries or the sum does not fit
 * @param putInAtValue what was put in up to and including the day of the value, null when there is no value
 * @param putInSince what was put in after the day of the value, null when there is nothing since or nothing to compare
 * @param gain gain or loss in euros at the day of the value, null when it cannot be worked out
 * @param percent the simple return, null when it cannot be worked out
 * @param needsPutIn a value but nothing put in on or before its day: no gain is shown, because the whole value would look like one
 */
public record InvestmentViews(String value, String valueDate, boolean hasFlows, String putIn, String putInAtValue, String putInSince, String gain, String percent,
        boolean needsPutIn, List<FlowRow> flows) {

    /** @param deposit false for a withdrawal; {@code amount} has no sign either way */
    public record FlowRow(long id, boolean deposit, String amount, String date, boolean linked) {
    }

    /** A flow typed by hand that looks like the same money as a proposal (issue #279). */
    public record MatchRow(long id, String amount, String date) {
    }

    /** A transfer proposed as a deposit or withdrawal; {@code otherAccount} is null when no row says which account is on the other side. */
    public record ProposalRow(long transactionId, boolean deposit, String amount, String date, String otherAccount, List<MatchRow> matches) {
    }

    /** A transfer the owner said is no deposit or withdrawal. */
    public record RejectedRow(long transactionId, boolean deposit, String amount, String date) {
    }

    static List<ProposalRow> proposals(List<InvestmentFlowProposal> proposals) {
        return proposals.stream().map(p -> new ProposalRow(p.transactionId(), !p.amount().isNegative(),
                Money.ofCents(Math.abs(p.amount().cents())).format(), DateText.longDate(p.date()), p.otherAccountName(),
                p.matches().stream().map(f -> new MatchRow(f.id(), Money.ofCents(Math.abs(f.amount().cents())).format(), DateText.longDate(f.date()))).toList()))
                .toList();
    }

    static List<RejectedRow> rejected(List<InvestmentFlowRejection> rejections) {
        return rejections.stream().map(r -> new RejectedRow(r.transactionId(), !r.amount().isNegative(),
                Money.ofCents(Math.abs(r.amount().cents())).format(), DateText.longDate(r.date()))).toList();
    }

    static InvestmentViews of(List<InvestmentFlow> flows, BalanceEntry newest) {
        List<InvestmentResult.Flow> plain = flows.stream().map(f -> new InvestmentResult.Flow(f.date(), f.amount().cents())).toList();
        InvestmentResult result = InvestmentResult.of(plain,
                newest == null ? null : new InvestmentResult.Value(newest.date(), newest.amount().cents()));
        String since = result.putInSince().isPresent() && result.putInSince().getAsLong() != 0
                ? Money.ofCents(result.putInSince().getAsLong()).format() : null;
        List<FlowRow> rows = flows.reversed().stream()
                .map(f -> new FlowRow(f.id(), !f.amount().isNegative(), Money.ofCents(Math.abs(f.amount().cents())).format(), DateText.longDate(f.date()), f.linked()))
                .toList();
        return new InvestmentViews(
                newest == null ? null : newest.amount().format(),
                newest == null ? null : DateText.longDate(newest.date()),
                !flows.isEmpty(),
                flows.isEmpty() || result.putIn().isEmpty() ? null : Money.ofCents(result.putIn().getAsLong()).format(),
                result.putInAtValue().isPresent() ? Money.ofCents(result.putInAtValue().getAsLong()).format() : null,
                since,
                result.gain().isPresent() ? Money.ofCents(result.gain().getAsLong()).format() : null,
                result.tenthsOfPercent().isPresent() ? InvestmentResult.percent(result.tenthsOfPercent().getAsLong()) : null,
                newest != null && !result.putInBeforeValue(),
                rows);
    }

    public boolean hasValue() {
        return valueDate != null;
    }
}
