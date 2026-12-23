package finances.importing;

/** A CSV import that cannot start or cannot be read at all. The message names the reason only, never the file's content. */
public class CsvImportException extends RuntimeException {

    public enum Reason {
        /** A setting is not one of the allowed ones, or a column is used twice in a way that would be a guess. */
        MAPPING_INVALID,
        /** No booking date column, or no amount (one column, or debit and credit). */
        MAPPING_INCOMPLETE,
        /** The file is empty or nothing was uploaded. */
        NO_FILE,
        TOO_LARGE,
        /** The file ends inside a quoted field: a quote was opened and never closed, so the rows after it would be read as one field. */
        UNCLOSED_QUOTE,
        /** CSV files can only be imported into an account whose source is a CSV file. */
        NOT_CSV_ACCOUNT,
        /** The uploaded file is no longer held (the app restarted, or it waited too long): upload it again. */
        UPLOAD_EXPIRED,
        /** The mapping differs from the saved one on rows the account already holds, and the owner did not confirm. */
        CONFIRMATION_REQUIRED
    }

    private final Reason reason;
    private final int row;

    public CsvImportException(Reason reason) {
        this(reason, 0);
    }

    /** The same, about one row of the file (counted from 1, the header row and blank rows included). */
    public CsvImportException(Reason reason, int row) {
        super("import refused: " + reason);
        this.reason = reason;
        this.row = row;
    }

    public Reason reason() {
        return reason;
    }

    /** The row the reason is about, or 0. */
    public int row() {
        return row;
    }
}
