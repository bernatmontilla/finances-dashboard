package finances.accounts;

import java.time.LocalDate;

/**
 * Next month's charge of a running fixed cost (issue #67): its expected date and where it stands. {@code TICKED} is the owner's early
 * tick, {@code MATCHED} a transaction already linked to it (and not unticked), {@code OPEN} neither.
 */
public record FixedCostNext(LocalDate expected, State state) {

    public enum State {
        OPEN,
        TICKED,
        MATCHED
    }
}
