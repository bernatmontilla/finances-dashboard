package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

/**
 * A savings goal the owner entered by hand on a savings or investment account (issue #126): a target, an optional date, and the part of
 * the account's balance set aside for it ({@code share}, null: what the balance leaves for it). Progress is worked out on read, never stored.
 */
public record SavingsGoal(long id, long accountId, String name, Money target, LocalDate targetDate, Money share, Status status,
        Instant createdAt, Instant changedAt) {

    public enum Status {
        ACTIVE,
        PAUSED,
        REACHED;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Status parse(String code) {
            for (Status status : values()) {
                if (status.code().equals(code)) {
                    return status;
                }
            }
            throw new IllegalArgumentException("unknown status");
        }
    }

    /** Open means active or paused: it keeps its share. A reached goal is history and has released it. */
    public boolean isOpen() {
        return status != Status.REACHED;
    }

    public boolean hasShare() {
        return share != null;
    }
}
