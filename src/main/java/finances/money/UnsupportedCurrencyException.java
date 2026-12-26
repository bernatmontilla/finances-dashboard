package finances.money;

/** An installation has one currency; an amount in another one is refused, never converted (PRODUCT: what it will not do). */
public class UnsupportedCurrencyException extends IllegalArgumentException {

    public UnsupportedCurrencyException() {
        super("only the currency of the installation is supported");
    }
}
