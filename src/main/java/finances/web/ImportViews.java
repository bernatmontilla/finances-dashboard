package finances.web;

import finances.accounts.Account;
import finances.importing.CsvMapping;
import finances.importing.ImportCheck;
import finances.importing.ImportReport;
import finances.importing.ParsedFile;
import finances.importing.RefusedRow;
import finances.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the import pages show and read: the settings as the form names them (words, not characters),
 * the columns as numbers from 1, the reasons as message keys. The templates hold no text.
 */
final class ImportViews {

    static final List<String> DELIMITERS = List.of("comma", "semicolon", "tab");
    static final List<String> DECIMALS = List.of("comma", "point");
    static final List<String> ENCODINGS = List.of("utf-8", "windows-1252");
    /** The column fields in the order they are shown; each has a message {@code import.field.<name>}. */
    static final List<String> FIELDS = List.of("date", "amount", "debit", "credit", "name", "iban", "description", "reference", "balance");
    static final int REFUSED_SHOWN = 10;

    private ImportViews() {
    }

    record Field(String name, int value) {
    }

    record Refused(int row, String reasonKey) {
    }

    record Preview(Account account, String token, String delimiter, String encoding, boolean header, String dateFormat,
            String decimal, List<Field> fields, int columns, List<String> headers, List<List<String>> rows, boolean complete,
            int read, int importable, int refusedCount, List<Refused> refused, String balance, String balanceDate,
            boolean balanceUndeterminable, int balanceDays, List<String> balanceLeftOut, boolean balanceUnplaced, int storedInRange, boolean allIncoming, CsvMapping mapping) {

        /** The file is read as values of an investment account, not as transactions (issue #280). */
        public boolean valuesOnly() {
            return mapping.valuesOnly();
        }

        /** How many values the file gives: the days that can be stored. */
        public int valueCount() {
            return balanceDays;
        }


        /** What the ticked box stands for: the mapping that was warned about, so another one needs its own tick. */
        public String confirmKey() {
            return ImportViews.confirmKey(mapping);
        }

        /** The rows may be stored a second time: the page asks for a confirmation. */
        public boolean needsConfirmation() {
            return storedInRange > 0;
        }

        public boolean hasRefused() {
            return !refused.isEmpty();
        }

        public boolean hasBalance() {
            return balance != null;
        }

        /** The file gives the balance of more than one day: the page says how many days will be looked at. */
        public boolean hasBalanceDays() {
            return balanceDays > 1;
        }

        /** Days with a balance that will not be stored because a row of that day cannot be read (issue #535). */
        public boolean hasBalanceLeftOut() {
            return !balanceLeftOut.isEmpty();
        }

        public String balanceLeftOutDays() {
            return String.join(", ", balanceLeftOut);
        }

        public boolean isEmpty() {
            return rows.isEmpty();
        }

        /** A cell or header too long for the table: it is cut off and opens to the whole text (issue #109). */
        public boolean clipped(String text) {
            return LongText.isLong(text, LongText.CELL);
        }
    }

    record Report(Account account, ImportReport report, List<Refused> refused, String balanceKey, boolean valuesOnly) {

        public boolean hasRefused() {
            return !refused.isEmpty();
        }

        public boolean hasBalanceResult() {
            return report.balance() != finances.importing.BalanceResult.NONE;
        }

        /** Some days of the file's balances were looked at: the report says how many were added and how many left alone. */
        public boolean hasBalanceDays() {
            return report.balanceDaysAdded() + report.balanceDaysKept() + report.balanceDaysCompleted() + report.balanceDaysRemoved() > 0;
        }

        /** An earlier file had stored some days only in part and this one holds them whole (issue #533). */
        public boolean hasCompletedDays() {
            return report.balanceDaysCompleted() > 0;
        }

        /** Days with a refused row were not stored (issue #535): the page names them. */
        public boolean hasLeftOutDays() {
            return !report.balanceDaysLeftOut().isEmpty();
        }

        public String leftOutDays() {
            return report.balanceDaysLeftOut().stream().map(java.time.LocalDate::toString).collect(java.util.stream.Collectors.joining(", "));
        }

        /** No day was stored because a refused row has no readable date (issue #535). */
        public boolean hasUnplacedRefusal() {
            return report.balanceDaysUnplaced();
        }

        /** The owner removed some imported days earlier: this file did not bring them back (issue #534). */
        public boolean hasRemovedDays() {
            return report.balanceDaysRemoved() > 0;
        }

        public boolean hasMoreRefused() {
            return report.refused() > refused.size();
        }
    }

    /** A value that is the same for the same mapping only (a consistency check, not a secret). */
    static String confirmKey(CsvMapping mapping) {
        return Integer.toHexString(mapping.toText().hashCode());
    }

    static String delimiterCode(char delimiter) {
        return delimiter == ',' ? "comma" : delimiter == ';' ? "semicolon" : "tab";
    }

    static char delimiter(String code) {
        return switch (code) {
            case "comma" -> ',';
            case "semicolon" -> ';';
            case "tab" -> '\t';
            default -> throw new IllegalArgumentException();
        };
    }

    static String encodingCode(String encoding) {
        return encoding.toLowerCase(Locale.ROOT);
    }

    static String encoding(String code) {
        return switch (code) {
            case "utf-8" -> CsvMapping.UTF_8;
            case "windows-1252" -> CsvMapping.WINDOWS_1252;
            default -> throw new IllegalArgumentException();
        };
    }

    static String decimalCode(char decimal) {
        return decimal == ',' ? "comma" : "point";
    }

    static char decimal(String code) {
        return switch (code) {
            case "comma" -> ',';
            case "point" -> '.';
            default -> throw new IllegalArgumentException();
        };
    }

    static int column(CsvMapping m, String field) {
        return switch (field) {
            case "date" -> m.date();
            case "amount" -> m.amount();
            case "debit" -> m.debit();
            case "credit" -> m.credit();
            case "name" -> m.name();
            case "iban" -> m.iban();
            case "description" -> m.description();
            case "reference" -> m.reference();
            default -> m.balance();
        };
    }

    /** The mapping a form asks for. A setting or column that is not one of the allowed ones refuses the whole form. */
    static CsvMapping mapping(Map<String, String> form) {
        try {
            return new CsvMapping(delimiter(form.getOrDefault("delimiter", "")), encoding(form.getOrDefault("encoding", "")),
                    "true".equals(form.get("header")), form.getOrDefault("dateFormat", ""), decimal(form.getOrDefault("decimal", "")),
                    number(form, "date"), number(form, "amount"), number(form, "debit"), number(form, "credit"),
                    number(form, "name"), number(form, "iban"), number(form, "description"), number(form, "reference"),
                    number(form, "balance"));
        } catch (IllegalArgumentException e) {
            throw new finances.importing.CsvImportException(finances.importing.CsvImportException.Reason.MAPPING_INVALID);
        }
    }

    private static int number(Map<String, String> form, String name) {
        String text = form.getOrDefault(name, "-1").strip();
        return text.isEmpty() ? -1 : Integer.parseInt(text);
    }

    static Preview preview(Account account, String token, CsvMapping m, List<List<String>> head, ParsedFile parsed,
            ImportCheck check) {
        List<Field> fields = new ArrayList<>();
        for (String name : FIELDS) {
            fields.add(new Field(name, column(m, name)));
        }
        int columns = head.stream().mapToInt(List::size).max().orElse(0);
        List<String> headers = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            headers.add(m.header() && !head.isEmpty() && i < head.get(0).size() ? head.get(0).get(i).strip() : "");
        }
        List<List<String>> rows = m.header() && !head.isEmpty() ? head.subList(1, head.size()) : head;
        List<Refused> refused = new ArrayList<>();
        int importable = 0;
        int refusedCount = 0;
        int read = 0;
        String balance = null;
        String balanceDate = null;
        boolean undeterminable = false;
        int balanceDays = 0;
        List<String> leftOut = new ArrayList<>();
        boolean unplaced = false;
        if (parsed != null) {
            read = parsed.rows();
            importable = parsed.transactions().size();
            refusedCount = parsed.refused().size();
            parsed.refused().stream().limit(REFUSED_SHOWN).forEach(r -> refused.add(refused(r)));
            if (parsed.balance() != null) {
                balance = Money.eur(parsed.balance().cents()).format();
                balanceDate = DateText.longDate(parsed.balance().date());
            }
            undeterminable = parsed.balanceUndeterminable();
            balanceDays = parsed.dailyBalances().size();
            if (m.balance() >= 0) {
                parsed.balanceDaysLeftOut().stream().limit(ImportReport.LISTED).forEach(d -> leftOut.add(DateText.longDate(d)));
                unplaced = parsed.balanceDaysUnplaced();
            }
        }
        return new Preview(account, token, delimiterCode(m.delimiter()), encodingCode(m.encoding()), m.header(), m.dateFormat(),
                decimalCode(m.decimal()), fields, columns, headers, rows, parsed != null, read, importable, refusedCount, refused,
                balance, balanceDate, undeterminable, balanceDays, leftOut, unplaced, check.storedInRange(), check.allIncoming(), m);
    }

    static Refused refused(RefusedRow row) {
        return new Refused(row.row(), "import.refusal." + row.reason().name().toLowerCase(Locale.ROOT));
    }

    static Report report(Account account, ImportReport report, CsvMapping mapping) {
        return new Report(account, report, report.refusedRows().stream().map(ImportViews::refused).toList(),
                "import.balance." + report.balance().name().toLowerCase(Locale.ROOT), mapping.valuesOnly());
    }
}
