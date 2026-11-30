package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The CSV writer of the export (issue #103), checked against a small RFC 4180 reader. Fictional data only. */
class CsvWriterTest {

    /** Reads RFC 4180 records back: quoted fields, doubled quotes, line breaks inside quotes. */
    static List<List<String>> parse(String text) {
        List<List<String>> records = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                row.add(field.toString());
                field.setLength(0);
                records.add(row);
                row = new ArrayList<>();
                i++;
            } else {
                field.append(c);
            }
        }
        return records;
    }

    private static String write(List<String> fields, boolean[] numeric) throws IOException {
        StringWriter out = new StringWriter();
        new CsvWriter(out).record(fields, numeric);
        return out.toString();
    }

    @Test
    void aFieldWithACommaAQuoteOrALineBreakComesBackUnchanged() throws IOException {
        List<String> fields = List.of("plain", "a, b", "say \"hi\"", "two\nlines", "windows\r\nlines", "");

        String csv = write(fields, new boolean[6]);

        assertThat(parse(csv)).containsExactly(fields);
        assertThat(csv).endsWith("\r\n");
    }

    @Test
    void aTextFieldThatStartsLikeAFormulaGetsALeadingApostrophe() throws IOException {
        for (String start : List.of("=1+1", "+1", "-1", "@SUM(A1)", "\tx", "\rx")) {
            assertThat(CsvWriter.field(start, false)).as(start).contains("'" + start);
        }
        assertThat(CsvWriter.field("a=b", false)).isEqualTo("a=b");
        assertThat(CsvWriter.field("Corner Grocery", false)).isEqualTo("Corner Grocery");
    }

    @Test
    void aNumericFieldIsWrittenAsItIsSoANegativeAmountStaysANumber() throws IOException {
        assertThat(write(List.of("-12.34", "-Corner"), new boolean[] {true, false})).isEqualTo("-12.34,'-Corner\r\n");
    }

    @Test
    void aGuardedFieldThatAlsoNeedsQuotesKeepsTheApostropheInsideTheQuotes() throws IOException {
        assertThat(CsvWriter.field("=A,B", false)).isEqualTo("\"'=A,B\"");
    }

    @Test
    void theFileCanStartWithAByteOrderMarkAndEveryLineEndsWithCrLf() throws IOException {
        StringWriter out = new StringWriter();
        CsvWriter csv = new CsvWriter(out);
        csv.writeByteOrderMark();
        csv.record(List.of("a", "b"));
        csv.record(List.of("c", "d"));

        assertThat(out.toString()).isEqualTo("﻿a,b\r\nc,d\r\n");
    }

    @Test
    void aNullFieldIsEmpty() throws IOException {
        StringWriter out = new StringWriter();
        List<String> fields = new ArrayList<>();
        fields.add(null);
        fields.add("x");
        new CsvWriter(out).record(fields);

        assertThat(out.toString()).isEqualTo(",x\r\n");
    }
}
