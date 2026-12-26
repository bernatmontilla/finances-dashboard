package finances.sync;

import finances.money.Money;
import finances.money.Regional;
import finances.money.SpendingSignals;
import java.text.MessageFormat;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;

/**
 * Builds the message of each kind of notification, from the facts of the event and the owner's switch <em>include amounts and names</em>
 * (docs/decisions/arch-notifications-ntfy.md). By default a message names the kind of event and the owner's own labels for a category, budget or
 * savings goal, never an amount, counterparty, fixed-cost or account name, person or IBAN; with the switch on it may add amounts and fixed-cost,
 * account and counterparty names; a person's name and an IBAN are never in a message. {@code NotificationPrivacyTest} builds every kind with the
 * switch off and on and fails for a kind it has no fixture for. The texts are in the message files, like every text a person reads, and in the language of the installation.
 */
public final class NotificationMessages {

    private static final String ELLIPSIS = "…";

    private NotificationMessages() {
    }

    /** The message of {@link NotificationKind#TEST}: no facts, so nothing to leave out. */
    public static NotificationMessage test() {
        return message(NotificationKind.TEST, text("notification.test.title"), text("notification.test.text"), 3, "/settings/notifications");
    }

    /** The sources whose failure is announced (issue #319). */
    public enum Source {
        BANK("bank", "/settings/sources#bank"), AFTER_TAX("afterTax", "/settings/sources#after-tax"), PRIVATE_EXPENSES("privateExpenses", "/settings/sources#private-expenses"),
        BUSINESS_FIXED_COSTS("businessFixedCosts", "/settings/sources#business-fixed-costs");

        private final String key;
        private final String pagePath;

        Source(String key, String pagePath) {
            this.key = key;
            this.pagePath = pagePath;
        }
    }

    /**
     * The message of {@link NotificationKind#CONSENT_ENDING} (issue #319): a bank consent ends in {@code daysLeft} days (0 is today). Never the
     * bank's name. With the switch on it names the accounts the consent feeds.
     */
    public static NotificationMessage consentEnding(long daysLeft, List<String> accountNames, boolean include) {
        String when = daysLeft <= 0 ? text("notification.consentEnding.today") : daysLeft == 1 ? text("notification.consentEnding.tomorrow")
                : format("notification.consentEnding.inDays", daysLeft);
        String body = format("notification.consentEnding.text", when);
        if (include && !accountNames.isEmpty()) {
            body = body + " " + format("notification.consentEnding.accounts", String.join(", ", accountNames));
        }
        return message(NotificationKind.CONSENT_ENDING, text("notification.consentEnding.title"), body, 4, "/settings/sources#bank");
    }

    /**
     * The message of {@link NotificationKind#SOURCE_FAILED} (issue #319, #43): the title names only the kind of source. With the switch on, the
     * bank sync names the account ({@code accountName}, null for the other sources). Never a reason, a holder or an IBAN.
     */
    public static NotificationMessage sourceFailed(Source source, String accountName, boolean include) {
        String body = text("notification.sourceFailed.text");
        if (include && source == Source.BANK && accountName != null && !accountName.isBlank()) {
            body = body + " " + format("notification.sourceFailed.account", accountName);
        }
        return message(NotificationKind.SOURCE_FAILED, text("notification.sourceFailed.title." + source.key), body, 4, source.pagePath);
    }

    /** The message of {@link NotificationKind#BACKUP_FAILED} (docs/decisions/automatic-backups.md): the folder is never named. */
    public static NotificationMessage backupFailed() {
        return message(NotificationKind.BACKUP_FAILED, text("notification.backupFailed.title"), text("notification.backupFailed.text"), 4, "/settings/backup");
    }

    /**
     * The message of {@link NotificationKind#BUDGET_PASSED} (issue #320): the title names the budget's category as the owner typed it. The amount
     * it is over by is added only with the switch on and only when no part of it is {@code stale} (issue #463, hard rule 9).
     */
    public static NotificationMessage budgetPassed(String categoryLabel, Money overBy, boolean include, boolean stale) {
        String body = text("notification.budgetPassed.text");
        if (include && !stale) {
            body = body + " " + format("notification.budgetPassed.over", overBy.format());
        }
        body = withStaleNote(body, stale);
        return message(NotificationKind.BUDGET_PASSED, format("notification.budgetPassed.title", categoryLabel), body, 4, "/budgets");
    }

    /**
     * The message of {@link NotificationKind#BUDGET_NEAR} (issue #438): the title names the budget's category as the owner typed it. What is left
     * and the limit are added only with the switch on and only when no part of it is {@code stale} (issue #463, hard rule 9).
     */
    public static NotificationMessage budgetNear(String categoryLabel, Money left, Money limit, boolean include, boolean stale) {
        String body = text("notification.budgetNear.text");
        if (include && !stale) {
            body = body + " " + format("notification.budgetNear.left", left.format(), limit.format());
        }
        body = withStaleNote(body, stale);
        return message(NotificationKind.BUDGET_NEAR, format("notification.budgetNear.title", categoryLabel), body, 3, "/budgets");
    }

    /**
     * The message of {@link NotificationKind#SPENDING_HIGH} (docs/decisions/spending-messages.md): the title names the category as the owner typed it.
     * What was spent and what usually is by this day are added only with the switch on and only when no part of it is {@code stale} (hard rule 9). It
     * links to the category's page of the month, which shows the payments.
     */
    public static NotificationMessage spendingHigh(long categoryId, String categoryLabel, YearMonth month, Money spent, Money usual, boolean include, boolean stale) {
        String body = text("notification.spendingHigh.text");
        if (include && !stale) {
            body = body + " " + format("notification.spendingHigh.figures", spent.format(), usual.format());
        }
        return message(NotificationKind.SPENDING_HIGH, format("notification.spendingHigh.title", categoryLabel), withStaleNote(body, stale), 3,
                "/spending?month=" + month + "&category=" + categoryId);
    }

    /**
     * The message of {@link NotificationKind#FREE_TO_SPEND_LOW} (issue #320): the title says whether the figure is below zero or below the
     * owner's threshold. The figure is added only with the switch on and only when no part of it is {@code stale} (issue #463, hard rule 9),
     * and the threshold's amount never.
     */
    public static NotificationMessage freeToSpendLow(Money figure, boolean include, boolean stale) {
        String body = text("notification.freeToSpend.text");
        if (include && !stale) {
            body = body + " " + format("notification.freeToSpend.figure", figure.format());
        }
        body = withStaleNote(body, stale);
        return message(NotificationKind.FREE_TO_SPEND_LOW, text(figure.isNegative() ? "notification.freeToSpend.title.zero" : "notification.freeToSpend.title.threshold"),
                body, 4, "/");
    }

    /**
     * The message of {@link NotificationKind#BUSINESS_AVAILABLE_LOW} (issue #439): the title says whether Business available is below zero or below the
     * owner's threshold. The figure is added only with the switch on and only when no part of it is {@code stale} (issue #463, hard rule 9), and the
     * threshold's amount never.
     */
    public static NotificationMessage businessAvailableLow(Money figure, boolean include, boolean stale) {
        String body = text("notification.businessAvailable.text");
        if (include && !stale) {
            body = body + " " + format("notification.businessAvailable.figure", figure.format());
        }
        body = withStaleNote(body, stale);
        return message(NotificationKind.BUSINESS_AVAILABLE_LOW,
                text(figure.isNegative() ? "notification.businessAvailable.title.zero" : "notification.businessAvailable.title.threshold"), body, 4, "/");
    }

    /**
     * The message of {@link NotificationKind#FORECAST_LOW} (issue #320): the title says whether the forecast's lowest point is below zero or
     * below the warning line. The lowest point and its date are added only with the switch on and only when no part of the forecast is
     * {@code stale} (issue #463, hard rule 9).
     */
    public static NotificationMessage forecastLow(Money lowest, LocalDate on, boolean include, boolean stale) {
        String body = text("notification.forecast.text");
        if (include && !stale) {
            body = body + " " + format("notification.forecast.lowest", lowest.format(), on.toString());
        }
        body = withStaleNote(body, stale);
        return message(NotificationKind.FORECAST_LOW, text(lowest.isNegative() ? "notification.forecast.title.zero" : "notification.forecast.title.line"),
                body, 4, "/forecast");
    }

    /**
     * The message of {@link NotificationKind#FIXED_COST_PRICE_CHANGED} (issue #321, #459): the title names only the kind of event. With the switch on
     * it adds the fixed cost's name, the amount charged, the stored amount and the counterparty ({@code counterparty}, null when it has none).
     */
    public static NotificationMessage fixedCostPriceChanged(String fixedCostName, String counterparty, Money charged, Money stored, boolean include) {
        String body = text("notification.fixedCostPrice.text");
        if (include) {
            body = body + " " + format("notification.fixedCostPrice.detail", fixedCostName, charged.format(), stored.format())
                    + named("notification.fixedCostPrice.counterparty", counterparty);
        }
        return message(NotificationKind.FIXED_COST_PRICE_CHANGED, text("notification.fixedCostPrice.title"), body, 4, "/fixed-costs");
    }

    /**
     * The message of {@link NotificationKind#FIXED_COST_MISSING} (issue #321, #459): the title names only the kind of event. With the switch on it
     * adds the fixed cost's name, the expected date, the stored amount and the counterparty ({@code counterparty}, null when it has none).
     */
    public static NotificationMessage fixedCostMissing(String fixedCostName, String counterparty, LocalDate expected, Money stored, boolean include) {
        String body = text("notification.fixedCostMissing.text");
        if (include) {
            body = body + " " + format("notification.fixedCostMissing.detail", fixedCostName, expected.toString(), stored.format())
                    + named("notification.fixedCostMissing.counterparty", counterparty);
        }
        return message(NotificationKind.FIXED_COST_MISSING, text("notification.fixedCostMissing.title"), body, 4, "/fixed-costs");
    }

    /** The most found payments a message names. */
    private static final int MOST_FOUND_NAMED = 3;

    /**
     * The message of {@link NotificationKind#FIXED_COST_FOUND} (docs/decisions/spending-messages.md): the title says how many were found. With the switch
     * on it says what each of the newest ones adds up to in a year, with its name when there is one; a name shaped like an IBAN is left out, as in {@link #named}.
     */
    static NotificationMessage fixedCostFound(List<FixedCostGoalNotifier.Found> found, boolean include) {
        String body = text("notification.fixedCostFound.text");
        if (include) {
            for (FixedCostGoalNotifier.Found one : found.subList(0, Math.min(MOST_FOUND_NAMED, found.size()))) {
                boolean unnamed = one.name() == null || one.name().isBlank() || NotificationService.looksLikeIban(one.name());
                body = body + " " + (unnamed ? format("notification.fixedCostFound.perYearOnly", one.perYear().format())
                        : format("notification.fixedCostFound.perYear", one.name().strip(), one.perYear().format()));
            }
        }
        return message(NotificationKind.FIXED_COST_FOUND, format("notification.fixedCostFound.title", found.size()), body, 3, "/fixed-costs/proposals");
    }

    /**
     * The message of {@link NotificationKind#GOAL_UNDER_WATER} (issue #321, #459): the title names the savings goal as the owner typed it. The
     * shortfall of the account and the account's name are added only with the switch on.
     */
    public static NotificationMessage goalUnderWater(String goalName, String accountName, Money shortfall, boolean include) {
        String body = text("notification.goalUnderWater.text");
        if (include) {
            body = body + " " + format("notification.goalUnderWater.shortfall", shortfall.format())
                    + named("notification.goalUnderWater.account", accountName);
        }
        return message(NotificationKind.GOAL_UNDER_WATER, format("notification.goalUnderWater.title", goalName), body, 4, "/goals");
    }

    /**
     * The message of {@link NotificationKind#GOAL_PAST_DATE} (issue #458, #459): the title names the savings goal as the owner typed it. The target
     * amount, the date and the account's name are added only with the switch on.
     */
    public static NotificationMessage goalPastDate(String goalName, String accountName, Money target, LocalDate targetDate, boolean include) {
        String body = text("notification.goalPastDate.text");
        if (include) {
            body = body + " " + format("notification.goalPastDate.detail", target.format(), targetDate.toString())
                    + named("notification.goalPastDate.account", accountName);
        }
        return message(NotificationKind.GOAL_PAST_DATE, format("notification.goalPastDate.title", goalName), body, 3, "/goals");
    }

    /**
     * A sentence that names a counterparty or an account (issue #459), with a leading space, or nothing: when the name is missing or blank, or
     * holds something shaped like an IBAN (some banks give an IBAN as the counterparty's name). Leaving it out keeps the rest of the message, which
     * the IBAN guard of {@link NotificationService#send} would otherwise refuse as a whole, every day (hard rule 7).
     */
    private static String named(String key, String name) {
        if (name == null || name.isBlank() || NotificationService.looksLikeIban(name)) {
            return "";
        }
        return " " + format(key, name.strip());
    }

    /** A figure with a stale part carries no amount (hard rule 9); this sentence says why, whatever the switch says (issue #463). */
    private static String withStaleNote(String body, boolean stale) {
        return stale ? body + " " + text("notification.staleFigure") : body;
    }

    /**
     * The message of {@link NotificationKind#WEEKLY_DIGEST} (issue #322): how many inbox rows, transfer proposals and fixed-cost proposals wait.
     * A count of zero is left out of the sentence (issue #465); when only inbox rows wait, the sentence ends without "waiting", which "to sort"
     * already says. Counts only, so it is the same with the switch on or off, and it links to the inbox.
     */
    public static NotificationMessage weeklyDigest(long toSort, long transferProposals, long fixedCostProposals) {
        List<String> parts = new java.util.ArrayList<>();
        if (toSort > 0) {
            parts.add(format("notification.weeklyDigest.toSort", toSort));
        }
        if (transferProposals > 0) {
            parts.add(format("notification.weeklyDigest.transferProposals", transferProposals));
        }
        if (fixedCostProposals > 0) {
            parts.add(format("notification.weeklyDigest.fixedCostProposals", fixedCostProposals));
        }
        String body = parts.isEmpty() ? text("notification.weeklyDigest.nothing")
                : format(parts.size() == 1 && toSort > 0 ? "notification.weeklyDigest.textToSortOnly" : "notification.weeklyDigest.text", String.join(", ", parts));
        return message(NotificationKind.WEEKLY_DIGEST, text("notification.weeklyDigest.title"), body, 3, "/review");
    }

    /**
     * The message of {@link NotificationKind#WEEKLY_SPENDING} (docs/decisions/spending-messages.md): how the seven days up to {@code to} compare with a
     * usual week, and the owner's label of the category furthest above its usual ({@code category}, null when none is). With the switch on it adds the
     * amounts and the counterparty that did most of it ({@code payee}, null when none did). When the week is not complete ({@code stale}) no amount leaves (hard rule 9), and "less"
     * or "as usual" is not said either: what is missing can only add spending, so only "more" is sure.
     */
    public static NotificationMessage weeklySpending(SpendingSignals.Level level, LocalDate to, Money spent, Money usual, String category, Money above,
            String payee, boolean include, boolean stale) {
        boolean unsure = stale && level != SpendingSignals.Level.MORE;
        String body = format("notification.weeklySpending." + (unsure ? "unsure" : level.name().toLowerCase(Locale.ROOT)), to.toString());
        boolean amounts = include && !stale;
        if (amounts) {
            body = body + " " + format("notification.weeklySpending.figures", spent.format(), usual.format());
        }
        if (category != null) {
            body = body + " " + (amounts ? format("notification.weeklySpending.aboveBy", category, above.format()) + named("notification.weeklySpending.payee", payee)
                    : format("notification.weeklySpending.above", category));
        }
        return message(NotificationKind.WEEKLY_SPENDING, text("notification.weeklySpending.title"), withStaleNote(body, stale), 3, "/");
    }

    /** Every builder ends here: the title and the text are cut to their limits, never refused. */
    static NotificationMessage message(NotificationKind kind, String title, String text, int priority, String pagePath) {
        return new NotificationMessage(kind, cut(title, NotificationMessage.MAX_TITLE), cut(text, NotificationMessage.MAX_TEXT), priority, pagePath);
    }

    /** At most {@code max} characters (code points): a longer text is cut and ends with an ellipsis. */
    static String cut(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, max - 1)) + ELLIPSIS;
    }

    private static String format(String key, Object... arguments) {
        return new MessageFormat(text(key), Regional.locale()).format(arguments);
    }

    private static String text(String key) {
        return Regional.language().text(key);
    }
}
