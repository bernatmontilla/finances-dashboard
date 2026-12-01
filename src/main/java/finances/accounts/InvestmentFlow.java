package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

/**
 * An amount the owner put into an investment account (a deposit) or took out of it (a withdrawal), entered by hand (issue #124).
 * {@code amount} is signed: positive for a deposit, negative for a withdrawal, never zero.
 */
public record InvestmentFlow(long id, long accountId, Money amount, LocalDate date, Instant enteredAt) {

    public enum Direction {
        DEPOSIT,
        WITHDRAWAL;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Direction parse(String code) {
            for (Direction direction : values()) {
                if (direction.code().equals(code)) {
                    return direction;
                }
            }
            throw new InvestmentException(InvestmentException.Reason.INVALID_DIRECTION);
        }
    }

    public Direction direction() {
        return amount.isNegative() ? Direction.WITHDRAWAL : Direction.DEPOSIT;
    }
}
