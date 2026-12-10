package finances.importing;

/** Why one row of a file was not imported. Never carries the row's content: only its number and this reason. */
public enum RefusalReason {
    /** The row has fewer columns than the date and the amount need. */
    TOO_FEW_COLUMNS,
    DATE_INVALID,
    DATE_IN_FUTURE,
    AMOUNT_EMPTY,
    AMOUNT_NOT_A_NUMBER,
    /** One separator and three digits ("1,234"): thousands or decimals, so it is refused, not guessed. */
    AMOUNT_AMBIGUOUS,
    AMOUNT_TOO_MANY_DECIMALS,
    AMOUNT_TOO_LARGE,
    /** Debit and credit both hold a value, or neither does. */
    DEBIT_AND_CREDIT,
    /** A debit or credit column holds a sign: which way it points would be a guess. */
    SIGN_IN_DEBIT_CREDIT,
    BALANCE_INVALID,
    /** A file of values: the row has no value (issue #280). */
    BALANCE_EMPTY,
    /** A file of values: the same date comes with a different value in another row, so which one counts would be a guess (issue #280). */
    DATE_REPEATED,
    /** The same reference came earlier in the file: a reference identifies one transaction, so a repeat would overwrite it. */
    DUPLICATE_REFERENCE,
    /** The account already holds a transaction with this reference but another date or amount: a repeat would overwrite it. */
    REFERENCE_CONFLICT
}
