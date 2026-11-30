package finances.backup;

import java.io.IOException;
import java.io.Writer;
import java.util.List;

/**
 * Writes CSV for the export of the owner's data (issue #103, {@code docs/contracts/transactions-csv.md}): comma separated, CRLF line ends,
 * RFC 4180 quoting. Pure: it knows nothing about transactions. A text field that a spreadsheet could take for a formula gets a leading
 * apostrophe; a numeric field is written as it is, so {@code -12.34} stays a number.
 */
public final class CsvWriter {

    private static final String END = "\r\n";

    private final Writer out;

    public CsvWriter(Writer out) {
        this.out = out;
    }

    /** The byte-order mark that makes a spreadsheet read the UTF-8 file as UTF-8. Written once, before the first record. */
    public void writeByteOrderMark() throws IOException {
        out.write('﻿');
    }

    /** One record of text fields ({@code null} is an empty field). */
    public void record(List<String> fields) throws IOException {
        record(fields, new boolean[fields.size()]);
    }

    /** One record; {@code numeric[i]} says the field at position {@code i} is a number or a date, written without the formula guard. */
    public void record(List<String> fields, boolean[] numeric) throws IOException {
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                out.write(',');
            }
            out.write(field(fields.get(i), numeric[i]));
        }
        out.write(END);
    }

    static String field(String value, boolean numeric) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String text = !numeric && startsAFormula(value.charAt(0)) ? "'" + value : value;
        boolean quote = text.indexOf(',') >= 0 || text.indexOf('"') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
        return quote ? '"' + text.replace("\"", "\"\"") + '"' : text;
    }

    private static boolean startsAFormula(char first) {
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }
}
