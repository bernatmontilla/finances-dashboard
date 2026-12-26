package finances.sync;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The kinds of notification (docs/decisions/arch-notifications-ntfy.md). Each later kind adds a value here, a builder in
 * {@link NotificationMessages} and a fixture in {@code NotificationPrivacyTest}, which fails for a kind that has none.
 *
 * <p>{@code switchable}: the owner can switch the kind off in Settings. {@code oncePerEvent}: the same event (the kind and its subject, ids
 * and periods only) is sent once, never repeated the next day. {@link #TEST} is neither: the owner can press the button again.
 */
public enum NotificationKind {

    TEST("test", false, false),

    /** A bank consent ends within 7 days (issue #319); once per consent and end date. */
    CONSENT_ENDING("consent_ending", true, true),

    /** The bank sync, the after-tax source or the private-expenses source failed two days in a row (issue #319, #43); once per failure streak. */
    SOURCE_FAILED("source_failed", true, true),

    /** An automatic backup could not be made (docs/decisions/automatic-backups.md); once until one is made again. */
    BACKUP_FAILED("backup_failed", true, true),

    /** A budget's spent amount plus fixed costs still to come passed its limit (issue #320); once per budget and month. */
    BUDGET_PASSED("budget_passed", true, true),

    /** A budget's spent amount plus fixed costs still to come reached the overview's near percent of its limit, not yet over it (issue #438); once per budget and month. */
    BUDGET_NEAR("budget_near", true, true),

    /** A category without a budget runs well above its usual spending this month (docs/decisions/spending-messages.md); once per category and month. */
    SPENDING_HIGH("spending_high", true, true),

    /** Private free to spend went below zero or below the owner's threshold (issue #320); once until it is back above. */
    FREE_TO_SPEND_LOW("free_to_spend_low", true, true),

    /** Business available went below zero or below the owner's threshold (issue #439); once until it is back above. */
    BUSINESS_AVAILABLE_LOW("business_available_low", true, true),

    /** The forecast's lowest point went below the overview's warning line (issue #320); once until it is back above. */
    FORECAST_LOW("forecast_low", true, true),

    /** A confirmed fixed cost's latest charge is outside the matching tolerance and not kept (issue #321); once per charge. */
    FIXED_COST_PRICE_CHANGED("fixed_cost_price_changed", true, true),

    /** A fixed cost's expected charge did not arrive within its window (issue #321); once per occurrence. */
    FIXED_COST_MISSING("fixed_cost_missing", true, true),

    /** Repeating spending was found that may be a new fixed cost (docs/decisions/spending-messages.md); once per proposal, one message for several. */
    FIXED_COST_FOUND("fixed_cost_found", true, true),

    /** The balance of a savings account is below what is assigned to its goals (issue #321); once per goal until it is back above. */
    GOAL_UNDER_WATER("goal_under_water", true, true),

    /** An open savings goal's target date passed and its balance does not meet the target (issue #458); once per goal and target date. */
    GOAL_PAST_DATE("goal_past_date", true, true),

    /** Everyday spending of the last seven days against a usual week (docs/decisions/spending-messages.md); once per ISO week. */
    WEEKLY_SPENDING("weekly_spending", true, true),

    /** How many rows wait in the inbox and how many proposals wait (issue #322); once per ISO week. */
    WEEKLY_DIGEST("weekly_digest", true, true);

    private final String code;
    private final boolean switchable;
    private final boolean oncePerEvent;

    NotificationKind(String code, boolean switchable, boolean oncePerEvent) {
        this.code = code;
        this.switchable = switchable;
        this.oncePerEvent = oncePerEvent;
    }

    /** What is stored and shown as a key: lower case, stable. */
    public String code() {
        return code;
    }

    public boolean switchable() {
        return switchable;
    }

    public boolean oncePerEvent() {
        return oncePerEvent;
    }

    public static Optional<NotificationKind> ofCode(String code) {
        return Arrays.stream(values()).filter(kind -> kind.code.equals(code)).findFirst();
    }

    /** The kinds the owner can switch, in the order Settings lists them. */
    public static List<NotificationKind> switchableKinds() {
        return Arrays.stream(values()).filter(NotificationKind::switchable).toList();
    }
}
