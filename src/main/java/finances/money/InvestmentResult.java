package finances.money;

import java.time.LocalDate;
import java.util.List;
import java.util.OptionalLong;

/**
 * Whether an investment went well (issue #124): the amount put in, the gain or loss at the date of the newest value, and a simple
 * return. Pure rules on plain values: no clock, no database, no web layer, and whole cents in {@code long} only (hard rule 8), so
 * no {@code double}, {@code float} or decimal.
 *
 * <p>The gain is measured at the day of the value: the value minus what was put in up to and including that day. A deposit made after
 * the newest value is not counted yet (it would show as a loss that is not one); it is reported apart in {@code putInSince}. The
 * return is the gain divided by that amount put in, in tenths of a percent, truncated toward zero: a simple return, not per year, and
 * it is empty when the amount put in is zero or less. Anything that would overflow a {@code long} is empty, never wrapped (and so is a
 * result of {@link Long#MIN_VALUE}, which {@link Money} cannot hold). With no deposit or withdrawal on or before the day of the value
 * there is no gain to show: the whole value would look like one, so the gain and the return are empty then.
 *
 * @param putIn everything put in minus everything taken out, over all days; empty when the sum does not fit
 * @param putInAtValue the same up to and including the day of the value; empty without a value or when the sum does not fit
 * @param putInSince what was put in (minus taken out) after the day of the value; empty without a value or when it does not fit
 * @param gain the value minus {@code putInAtValue}; empty without a value or when the difference does not fit
 * @param tenthsOfPercent {@code gain} divided by {@code putInAtValue}, in tenths of a percent
 * @param putInBeforeValue whether any deposit or withdrawal is dated on or before the day of the value (false without a value)
 */
public record InvestmentResult(OptionalLong putIn, OptionalLong putInAtValue, OptionalLong putInSince, OptionalLong gain,
        OptionalLong tenthsOfPercent, boolean putInBeforeValue) {

    /** One deposit (positive) or withdrawal (negative) on a day, in whole cents. */
    public record Flow(LocalDate day, long cents) {
    }

    /** The newest value of the account: the day it is from and whole cents. */
    public record Value(LocalDate day, long cents) {
    }

    /** @param value the newest value, or null when there is none */
    public static InvestmentResult of(List<Flow> flows, Value value) {
        OptionalLong total = sum(flows, null, false);
        if (value == null) {
            return new InvestmentResult(total, OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty(), false);
        }
        OptionalLong atValue = sum(flows, value.day(), false);
        OptionalLong since = sum(flows, value.day(), true);
        boolean before = flows.stream().anyMatch(flow -> !flow.day().isAfter(value.day()));
        OptionalLong gain = OptionalLong.empty();
        if (atValue.isPresent() && before) {
            try {
                long difference = Math.subtractExact(value.cents(), atValue.getAsLong());
                gain = difference == Long.MIN_VALUE ? OptionalLong.empty() : OptionalLong.of(difference);
            } catch (ArithmeticException e) {
                gain = OptionalLong.empty();
            }
        }
        OptionalLong tenths = OptionalLong.empty();
        if (gain.isPresent() && atValue.getAsLong() > 0) {
            try {
                tenths = OptionalLong.of(Math.multiplyExact(gain.getAsLong(), 1000L) / atValue.getAsLong());
            } catch (ArithmeticException e) {
                tenths = OptionalLong.empty();
            }
        }
        return new InvestmentResult(total, atValue, since, gain, tenths, before);
    }

    /** The return as text with one decimal: {@code 12.3%}, {@code -4.5%}, {@code 0.0%}; {@code 12,3%} in Dutch and {@code 12,3 %} in Spanish. */
    public static String percent(long tenthsOfPercent) {
        long absolute = Math.abs(tenthsOfPercent); // a gain of Long.MIN_VALUE cannot get here: the multiplication refused it
        return (tenthsOfPercent < 0 ? "-" : "") + absolute / 10 + Regional.language().decimal() + absolute % 10
                + (Regional.language() == Language.SPANISH ? "\u00A0%" : "%");
    }

    /** Sums the flows up to and including {@code day} ({@code after} false), or the ones after it ({@code after} true); null day: all. */
    private static OptionalLong sum(List<Flow> flows, LocalDate day, boolean after) {
        long total = 0;
        try {
            for (Flow flow : flows) {
                boolean counts = day == null || (after ? flow.day().isAfter(day) : !flow.day().isAfter(day));
                if (counts) {
                    total = Math.addExact(total, flow.cents());
                }
            }
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
        return total == Long.MIN_VALUE ? OptionalLong.empty() : OptionalLong.of(total);
    }
}
