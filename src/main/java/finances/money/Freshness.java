package finances.money;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * When a figure counts as stale (hard rule 9, PRODUCT invariant 4). Pure rules on plain values: no clock,
 * no database, no web layer. The caller works out the facts (the last successful sync, whether the last
 * run failed, whether the consent ended, the date of the balance) and gets back the one reason that
 * matters most, or nothing when the figure is fresh.
 *
 * <p>Every limit is "older than": exactly on the limit is still fresh, one second or one day more is stale.
 */
public final class Freshness {

    private Freshness() {
    }

    /** Why a figure is stale, most pressing first: the order is the order they are checked in. */
    public enum Reason {
        /** The consent at the bank has ended: nothing new comes in until it is renewed. */
        CONSENT_EXPIRED,
        /** The newest sync run of the account failed ({@link Stale#detail()} is its short reason code). */
        SYNC_FAILED,
        /** The last successful sync is older than the limit for a bank account. */
        SYNC_OLD,
        /** A balance typed in or imported is older than the limit for its kind of account. */
        NOT_UPDATED,
        /** The newest fetch of the after-tax source failed ({@link Stale#detail()} is its short reason code). */
        SOURCE_FAILED,
        /** The after-tax value's own {@code as_of} is older than the limit. */
        SOURCE_OLD
    }

    /**
     * A stale figure. {@code age} is how long ago the last successful sync ({@link Reason#SYNC_OLD}) or the
     * balance ({@link Reason#NOT_UPDATED}, a whole number of days) was; zero for the other reasons.
     * {@code detail} is the short code of a failed run for {@link Reason#SYNC_FAILED}, else null.
     */
    public record Stale(Reason reason, Duration age, String detail) {
    }

    /**
     * How old a figure may get before it is stale: hours for a bank account (it is fetched every day), days
     * for what is updated by hand, per kind of account. Who needs them asks a supplier each time, because the owner can change them in Settings;
     * fixed limits are their own supplier.
     */
    public record Limits(int bankSyncHours, int currentDays, int savingsDays, int investmentDays, int debtDays, int afterTaxHours,
            int privateExpensesHours, int businessFixedCostsHours) implements Supplier<Limits> {

        public static final int DEFAULT_BANK_SYNC_HOURS = 36;
        public static final int DEFAULT_CURRENT_DAYS = 14;
        public static final int DEFAULT_SAVINGS_DAYS = 45;
        public static final int DEFAULT_INVESTMENT_DAYS = 100;
        public static final int DEFAULT_DEBT_DAYS = 100;
        public static final int DEFAULT_AFTER_TAX_HOURS = 48;
        public static final int DEFAULT_PRIVATE_EXPENSES_HOURS = 48;
        public static final int DEFAULT_BUSINESS_FIXED_COSTS_HOURS = 48;

        public Limits {
            if (bankSyncHours < 1 || currentDays < 1 || savingsDays < 1 || investmentDays < 1 || debtDays < 1 || afterTaxHours < 1
                    || privateExpensesHours < 1 || businessFixedCostsHours < 1) {
                throw new IllegalArgumentException("Every freshness limit under finances.freshness must be 1 or more.");
            }
        }

        /** The limits of the balances, with the default limits for the two sources. */
        public Limits(int bankSyncHours, int currentDays, int savingsDays, int investmentDays, int debtDays) {
            this(bankSyncHours, currentDays, savingsDays, investmentDays, debtDays, DEFAULT_AFTER_TAX_HOURS);
        }

        /** The limits of the balances and the after-tax source, with the default limit for the private-expenses source. */
        public Limits(int bankSyncHours, int currentDays, int savingsDays, int investmentDays, int debtDays, int afterTaxHours) {
            this(bankSyncHours, currentDays, savingsDays, investmentDays, debtDays, afterTaxHours, DEFAULT_PRIVATE_EXPENSES_HOURS);
        }

        /** Every limit but the one of the business-fixed-costs source (issue #175), which has its default. */
        public Limits(int bankSyncHours, int currentDays, int savingsDays, int investmentDays, int debtDays, int afterTaxHours,
                int privateExpensesHours) {
            this(bankSyncHours, currentDays, savingsDays, investmentDays, debtDays, afterTaxHours, privateExpensesHours,
                    DEFAULT_BUSINESS_FIXED_COSTS_HOURS);
        }

        public static Limits defaults() {
            return new Limits(DEFAULT_BANK_SYNC_HOURS, DEFAULT_CURRENT_DAYS, DEFAULT_SAVINGS_DAYS, DEFAULT_INVESTMENT_DAYS,
                    DEFAULT_DEBT_DAYS, DEFAULT_AFTER_TAX_HOURS, DEFAULT_PRIVATE_EXPENSES_HOURS, DEFAULT_BUSINESS_FIXED_COSTS_HOURS);
        }

        @Override
        public Limits get() {
            return this;
        }

        public Duration afterTax() {
            return Duration.ofHours(afterTaxHours);
        }

        /** How old the {@code as_of} of the private-expenses source may get (issue #117); the rule is the one of {@link Freshness#afterTax}. */
        public Duration privateExpenses() {
            return Duration.ofHours(privateExpensesHours);
        }

        /** How old the {@code as_of} of the business-fixed-costs source may get (issue #175); the rule is the one of {@link Freshness#afterTax}. */
        public Duration businessFixedCosts() {
            return Duration.ofHours(businessFixedCostsHours);
        }

        public Duration bankSync() {
            return Duration.ofHours(bankSyncHours);
        }
    }

    /**
     * A bank account. A consent that ended wins over a failed run, which wins over an old sync.
     *
     * @param lastSuccess when the newest successful sync started, or null when there has been none
     * @param lastFailure the short reason code of the newest run when it failed, else null
     * @param consentEnded whether the consent is expired, revoked, past its date or without its session
     */
    public static Optional<Stale> bank(Instant now, Instant lastSuccess, String lastFailure, boolean consentEnded, Duration limit) {
        if (consentEnded) {
            return Optional.of(new Stale(Reason.CONSENT_EXPIRED, Duration.ZERO, null));
        }
        if (lastFailure != null) {
            return Optional.of(new Stale(Reason.SYNC_FAILED, Duration.ZERO, lastFailure));
        }
        if (lastSuccess != null) {
            Duration age = Duration.between(lastSuccess, now);
            if (age.compareTo(limit) > 0) {
                return Optional.of(new Stale(Reason.SYNC_OLD, age, null));
            }
        }
        return Optional.empty();
    }

    /** An account updated by hand (a manual or CSV one): stale when its balance is more than {@code limitDays} days old. */
    public static Optional<Stale> byHand(LocalDate balanceDate, LocalDate today, int limitDays) {
        long days = ChronoUnit.DAYS.between(balanceDate, today);
        if (days > limitDays) {
            return Optional.of(new Stale(Reason.NOT_UPDATED, Duration.ofDays(days), null));
        }
        return Optional.empty();
    }

    /**
     * The after-tax value (issue #18), and with another limit the private-expenses source (issue #117): the rule of a source that is asked
     * for a figure with its own {@code as_of} is one rule. A failed newest fetch wins over an old {@code as_of}: it is the newest news and says
     * why. The age is counted from the value's own {@code as_of}, not from when it was received; one in the (tolerated)
     * future is zero days old.
     *
     * @param asOf when the source calculated the newest stored value, or null when there is none yet
     * @param lastFailure the short reason code of the newest fetch when it failed, else null
     */
    public static Optional<Stale> afterTax(Instant now, Instant asOf, String lastFailure, Duration limit) {
        if (lastFailure != null && asOf != null) {
            return Optional.of(new Stale(Reason.SOURCE_FAILED, Duration.ZERO, lastFailure));
        }
        if (asOf != null) {
            Duration age = Duration.between(asOf, now);
            if (age.compareTo(limit) > 0) {
                return Optional.of(new Stale(Reason.SOURCE_OLD, age, null));
            }
        }
        return Optional.empty();
    }
}
