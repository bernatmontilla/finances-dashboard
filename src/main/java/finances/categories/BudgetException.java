package finances.categories;

/** A rule of the budgets that refused a change. The message names the reason only, never a name or an amount (hard rule 11). */
public class BudgetException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        /** The category exists only for the business scope: budgets are for private categories. */
        BUSINESS_ONLY,
        /** An archived category is no longer offered, so it gets no new limit. */
        ARCHIVED,
        /** A limit of zero is no limit: remove the budget instead. */
        LIMIT_ZERO,
        LIMIT_NEGATIVE,
        LIMIT_TOO_LARGE,
        /** The amount is in a currency other than the installation's: it is refused, not converted (hard rule 8). */
        NOT_EURO,
        /** Removing a budget that no limit applies to this month. */
        NO_BUDGET,
        MONTH_INVALID,
        /** A limit set for a month before this one: earlier months never change (issue #199). */
        MONTH_PAST,
        /** A limit set further ahead than {@link BudgetService#MAX_MONTHS_AHEAD} months (issue #199). */
        MONTH_TOO_FAR
    }

    private final Reason reason;

    public BudgetException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
