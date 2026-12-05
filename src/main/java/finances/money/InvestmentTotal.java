package finances.money;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * The total gain or loss over all investment accounts (issue #281): adds up the {@link InvestmentResult} of each account. Pure rules on
 * plain values: no clock, no database, no web layer, whole cents in {@code long} only (hard rule 8).
 *
 * <p>An account counts only when its own result has a gain, the same gain its account page shows. Every other account is left out with
 * its reason and is named, so the total is never taken for the total of all accounts when it is not. The total put in is the sum of what
 * each counted account had put in at the day of its own value (what the gain is measured against); what was put in after a value is not
 * part of it. Anything that would overflow a {@code long} is "too large", never a wrapped number (and so is a result of
 * {@link Long#MIN_VALUE}, which {@link Money} cannot hold). The return is the total gain divided by the total put in, in tenths of a
 * percent, truncated toward zero: a simple return, not per year; empty when the total put in is zero or less or does not fit.
 */
public final class InvestmentTotal {

    private InvestmentTotal() {
    }

    /** One investment account: {@code hasValue} is false while it has no balance. */
    public record Item(long id, String name, boolean hasValue, InvestmentResult result) {
    }

    /** Why an account is not in the total. */
    public enum Reason {
        NO_VALUE, NO_PUT_IN, TOO_LARGE
    }

    /** An account that is not in the total, with the reason. */
    public record LeftOut(long id, String name, Reason reason) {
    }

    /** Whether a total is there: no account counted, the total, or a sum that does not fit. */
    public enum Status {
        NONE, KNOWN, TOO_LARGE
    }

    /**
     * @param accounts how many investment accounts there are, counted or not
     * @param counted the ids of the accounts in the total
     * @param gain the total gain or loss; meaningful only when {@code status} is {@link Status#KNOWN}
     * @param putIn the total put in at each value's day; empty when it does not fit
     * @param putInSince the total put in (minus taken out) after the day of each counted account's value (issue #334); not part of the gain,
     *         it counts once a newer value is entered; empty when there is no account counted or the sum does not fit
     * @param tenthsOfPercent the simple return in tenths of a percent; empty when it cannot be worked out
     */
    public record Outcome(int accounts, List<Long> counted, List<LeftOut> leftOut, Status status, long gain, OptionalLong putIn,
            OptionalLong putInSince, OptionalLong tenthsOfPercent) {

        public Outcome {
            counted = List.copyOf(counted);
            leftOut = List.copyOf(leftOut);
        }
    }

    public static Outcome of(List<Item> items) {
        List<Long> counted = new ArrayList<>();
        List<LeftOut> leftOut = new ArrayList<>();
        long gain = 0;
        long putIn = 0;
        boolean gainFits = true;
        boolean putInFits = true;
        long since = 0;
        boolean sinceFits = true;
        for (Item item : items) {
            InvestmentResult result = item.result();
            if (result.gain().isEmpty()) {
                Reason reason = !item.hasValue() ? Reason.NO_VALUE : !result.putInBeforeValue() ? Reason.NO_PUT_IN : Reason.TOO_LARGE;
                leftOut.add(new LeftOut(item.id(), item.name(), reason));
                continue;
            }
            counted.add(item.id());
            if (gainFits) {
                try {
                    gain = Math.addExact(gain, result.gain().getAsLong());
                } catch (ArithmeticException e) {
                    gainFits = false;
                }
            }
            if (sinceFits) {
                if (result.putInSince().isEmpty()) {
                    sinceFits = false;
                } else {
                    try {
                        since = Math.addExact(since, result.putInSince().getAsLong());
                    } catch (ArithmeticException e) {
                        sinceFits = false;
                    }
                }
            }
            if (putInFits) {
                if (result.putInAtValue().isEmpty()) {
                    putInFits = false;
                } else {
                    try {
                        putIn = Math.addExact(putIn, result.putInAtValue().getAsLong());
                    } catch (ArithmeticException e) {
                        putInFits = false;
                    }
                }
            }
        }
        if (counted.isEmpty()) {
            return new Outcome(items.size(), counted, leftOut, Status.NONE, 0, OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty());
        }
        if (!gainFits || gain == Long.MIN_VALUE) {
            return new Outcome(items.size(), counted, leftOut, Status.TOO_LARGE, 0, OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty());
        }
        OptionalLong total = putInFits && putIn != Long.MIN_VALUE ? OptionalLong.of(putIn) : OptionalLong.empty();
        OptionalLong sinceTotal = sinceFits && since != Long.MIN_VALUE ? OptionalLong.of(since) : OptionalLong.empty();
        OptionalLong tenths = OptionalLong.empty();
        if (total.isPresent() && total.getAsLong() > 0) {
            try {
                tenths = OptionalLong.of(Math.multiplyExact(gain, 1000L) / total.getAsLong());
            } catch (ArithmeticException e) {
                tenths = OptionalLong.empty();
            }
        }
        return new Outcome(items.size(), counted, leftOut, Status.KNOWN, gain, total, sinceTotal, tenths);
    }
}
