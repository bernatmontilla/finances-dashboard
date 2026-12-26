package finances.importing;

import finances.accounts.DeliveredTransaction;
import finances.accounts.TransactionStatus;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.Regional;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Turns the bytes of a bank's CSV export into transactions, row by row, with a {@link CsvMapping}.
 * A row that cannot be read is refused with a reason and the others still count; nothing is guessed
 * (an ambiguous amount, a date that does not exist, a debit and a credit in one row). Nothing here
 * is logged and no reason carries a value (hard rule 11).
 */
public final class CsvFile {

    static final int HEAD_RECORDS = 11;

    private CsvFile() {
    }

    // ----- bytes to text

    /** The text of the file in the given encoding; a UTF-8 byte order mark is dropped whichever encoding is chosen. */
    public static String decode(byte[] bytes, String encoding) {
        int start = hasBom(bytes) ? 3 : 0;
        var charset = encoding.equals(CsvMapping.UTF_8) ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName("windows-1252");
        return new String(bytes, start, bytes.length - start, charset);
    }

    /** UTF-8 when the bytes are valid UTF-8 (a byte order mark or not), otherwise Windows-1252. */
    static String detectEncoding(byte[] bytes) {
        int start = hasBom(bytes) ? 3 : 0;
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, bytes.length - start));
            return CsvMapping.UTF_8;
        } catch (CharacterCodingException e) {
            return CsvMapping.WINDOWS_1252;
        }
    }

    private static boolean hasBom(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
    }

    // ----- reading a file

    /**
     * Reads the whole file with the mapping. {@code today} is the newest date a row may have: a booking
     * date in the future is refused.
     *
     * @throws CsvImportException {@code MAPPING_INCOMPLETE} when there is no date or no amount column, {@code UNCLOSED_QUOTE} when the
     *         file ends inside quotes
     */
    public static ParsedFile parse(byte[] bytes, CsvMapping mapping, LocalDate today) {
        return parse(bytes, mapping, today, t -> false);
    }

    /**
     * As {@link #parse(byte[], CsvMapping, LocalDate)}; a row with a reference whose transaction
     * {@code conflicts} (the store holds another transaction under that reference) is refused.
     */
    public static ParsedFile parse(byte[] bytes, CsvMapping mapping, LocalDate today, Predicate<DeliveredTransaction> conflicts) {
        return read(bytes, mapping, today, conflicts, 0);
    }

    /**
     * Reads only the first {@code maxRows} data rows (header and blank lines not counted): enough to tell whether
     * a mapping fits a file, without reading the rest of a large one.
     */
    public static ParsedFile parseHead(byte[] bytes, CsvMapping mapping, LocalDate today, int maxRows) {
        return read(bytes, mapping, today, t -> false, maxRows);
    }

    private static ParsedFile read(byte[] bytes, CsvMapping mapping, LocalDate today, Predicate<DeliveredTransaction> conflicts,
            int maxRows) {
        if (!mapping.isComplete()) {
            throw new CsvImportException(CsvImportException.Reason.MAPPING_INCOMPLETE);
        }
        String text = decode(bytes, mapping.encoding());
        Reader reader = new Reader(mapping, today, conflicts, maxRows);
        try {
            if (maxRows > 0) {
                CsvParser.records(text, mapping.delimiter(), reader::accept);
            } else {
                CsvParser.wholeFile(text, mapping.delimiter(), reader::accept);
            }
        } catch (StopReading done) {
            // the rows asked for have been read
        }
        return reader.result();
    }

    /** The first records of a file as they are, for the preview (a header row included), and the number of columns they show. */
    public static List<List<String>> head(String text, char delimiter) {
        List<List<String>> head = new ArrayList<>();
        try {
            CsvParser.records(text, delimiter, record -> {
                if (!CsvParser.isBlank(record)) {
                    head.add(record);
                }
                if (head.size() >= HEAD_RECORDS) {
                    throw new StopReading();
                }
            });
        } catch (StopReading done) {
            // enough
        }
        return head;
    }

    private static final class StopReading extends RuntimeException {
        StopReading() {
            super(null, null, false, false);
        }
    }

    private static final class Reader {

        private final CsvMapping mapping;
        private final LocalDate today;
        private final List<DeliveredTransaction> transactions = new ArrayList<>();
        private final List<RefusedRow> refused = new ArrayList<>();
        private final List<List<String>> head = new ArrayList<>();
        private int record;
        private boolean headerSeen;
        private final Set<String> references = new HashSet<>();
        private int rows;
        private int columns;
        private LocalDate firstDate;
        private LocalDate lastDate;
        private LocalDate previousDate;
        private boolean wentBack; // a row is dated before the row above it
        private boolean wentForward; // a row is dated after the row above it
        private LocalDate rowDate; // the date of the row being read, once it could be read (a refused row's day is known from it)
        private LocalDate oldestDate; // the oldest and newest date of every row whose date could be read, refused rows too
        private LocalDate newestDate;
        private final java.util.TreeSet<LocalDate> refusedDays = new java.util.TreeSet<>(); // days that hold a refused row
        private final java.util.TreeSet<LocalDate> refusedDaysWithBalance = new java.util.TreeSet<>(); // refused rows that had a balance cell
        private boolean refusedWithoutDay; // a refused row whose date could not be read: its day is not known
        private final TreeMap<LocalDate, List<Long>> balancesByDay = new TreeMap<>(); // per booking date, one entry per row in file order (null: no balance cell)

        private final Predicate<DeliveredTransaction> conflicts;
        private final int maxRows; // 0: the whole file

        Reader(CsvMapping mapping, LocalDate today, Predicate<DeliveredTransaction> conflicts, int maxRows) {
            this.mapping = mapping;
            this.today = today;
            this.conflicts = conflicts;
            this.maxRows = maxRows;
        }

        void accept(List<String> cells) {
            record++;
            if (head.size() < HEAD_RECORDS && !CsvParser.isBlank(cells)) {
                head.add(cells);
            }
            if (record <= 50) {
                columns = Math.max(columns, cells.size());
            }
            if (CsvParser.isBlank(cells)) {
                return;
            }
            if (mapping.header() && !headerSeen) {
                headerSeen = true; // the first line that is not blank, as the preview shows it
                return;
            }
            rows++;
            rowDate = null;
            try {
                read(cells);
            } catch (RowRefused e) {
                refused.add(new RefusedRow(record, e.reason));
                if (rowDate != null) {
                    refusedDays.add(rowDate);
                    if (!optional(cells, mapping.balance()).isEmpty()) {
                        refusedDaysWithBalance.add(rowDate);
                    }
                } else {
                    refusedWithoutDay = true;
                }
            }
            if (maxRows > 0 && rows >= maxRows) {
                throw new StopReading();
            }
        }

        private void read(List<String> cells) {
            String dateCell = required(cells, mapping.date());
            LocalDate date = date(dateCell);
            if (mapping.valuesOnly()) {
                readValue(cells, date);
                return;
            }
            long cents;
            if (mapping.amount() >= 0) {
                cents = amount(required(cells, mapping.amount()));
            } else {
                String debit = required(cells, mapping.debit());
                String credit = required(cells, mapping.credit());
                cents = debitCredit(debit, credit);
            }
            Long balance = null;
            String balanceCell = optional(cells, mapping.balance());
            if (!balanceCell.isEmpty()) {
                try {
                    balance = Amounts.parse(balanceCell, mapping.decimal()).cents();
                } catch (AmountFormatException e) {
                    throw new RowRefused(RefusalReason.BALANCE_INVALID);
                }
            }

            String reference = optional(cells, mapping.reference());
            if (!reference.isEmpty() && !references.add(reference)) {
                // The store identifies a transaction by its reference: a repeat would overwrite the first one.
                throw new RowRefused(RefusalReason.DUPLICATE_REFERENCE);
            }

            DeliveredTransaction delivered = new DeliveredTransaction(date, null, cents, Regional.currency(), optional(cells, mapping.name()),
                    optional(cells, mapping.iban()), optional(cells, mapping.description()), TransactionStatus.BOOKED,
                    reference, String.join("\t", cells));
            if (!reference.isEmpty() && conflicts.test(delivered)) {
                // An earlier import holds another transaction under this reference: delivering it would overwrite that one.
                throw new RowRefused(RefusalReason.REFERENCE_CONFLICT);
            }
            transactions.add(delivered);

            // Empty rows are kept too: the row that ends a day may be one of them (result() decides).
            balancesByDay.computeIfAbsent(date, d -> new ArrayList<>()).add(balance);
        }

        /**
         * A file of values (issue #280): the row is the value of the account on its date. No transaction is made. The same date with
         * the same value twice is one value; with another value it is refused and the date is left out, as no row can be called the
         * right one.
         */
        private void readValue(List<String> cells, LocalDate date) {
            String cell = required(cells, mapping.balance());
            if (cell.isEmpty()) {
                throw new RowRefused(RefusalReason.BALANCE_EMPTY);
            }
            long value;
            try {
                value = Amounts.parse(cell, mapping.decimal()).cents();
            } catch (AmountFormatException e) {
                throw new RowRefused(RefusalReason.BALANCE_INVALID);
            }
            List<Long> seen = balancesByDay.get(date);
            if (seen != null && !seen.contains(value)) {
                refusedDays.add(date);
                refusedDaysWithBalance.add(date);
                throw new RowRefused(RefusalReason.DATE_REPEATED);
            }
            balancesByDay.computeIfAbsent(date, d -> new ArrayList<>()).add(value);
        }

        private String required(List<String> cells, int column) {
            if (column >= cells.size()) {
                throw new RowRefused(RefusalReason.TOO_FEW_COLUMNS);
            }
            return cells.get(column).strip();
        }

        private String optional(List<String> cells, int column) {
            return column < 0 || column >= cells.size() ? "" : cells.get(column).strip();
        }

        /**
         * The date of a row. From here on the row's day is known, so a later refusal of the row (its amount, its balance, its reference)
         * still names the day it belongs to, and the day counts for the order of the file and for its first and last date.
         */
        private LocalDate date(String cell) {
            LocalDate date;
            try {
                date = LocalDate.parse(cell, mapping.dateFormatter());
            } catch (DateTimeParseException e) {
                throw new RowRefused(RefusalReason.DATE_INVALID);
            }
            rowDate = date;
            if (firstDate == null) {
                firstDate = date;
            }
            lastDate = date;
            if (previousDate != null) {
                wentBack |= date.isBefore(previousDate);
                wentForward |= date.isAfter(previousDate);
            }
            previousDate = date;
            oldestDate = oldestDate == null || date.isBefore(oldestDate) ? date : oldestDate;
            if (date.isAfter(today)) {
                // A refused row in the future is not part of the file's days: it must not make today look like a day that is complete.
                throw new RowRefused(RefusalReason.DATE_IN_FUTURE);
            }
            newestDate = newestDate == null || date.isAfter(newestDate) ? date : newestDate;
            return date;
        }

        private long amount(String cell) {
            try {
                return Amounts.parse(cell, mapping.decimal()).cents();
            } catch (AmountFormatException e) {
                throw new RowRefused(refusal(e.reason()));
            }
        }

        /** Debit and credit are unsigned magnitudes: money out is negative, money in positive; exactly one of them is filled. */
        private long debitCredit(String debit, String credit) {
            if (debit.isEmpty() == credit.isEmpty()) {
                throw new RowRefused(RefusalReason.DEBIT_AND_CREDIT);
            }
            String cell = debit.isEmpty() ? credit : debit;
            if (cell.startsWith("-") || cell.startsWith("+")) {
                throw new RowRefused(RefusalReason.SIGN_IN_DEBIT_CREDIT);
            }
            long cents = amount(cell);
            return debit.isEmpty() ? cents : -cents;
        }

        /**
         * One end-of-day balance per booking date that has a balance. A day whose rows all have the same balance takes
         * it. Otherwise the order of the file tells which row is the last of the day, but only when the dates of the whole
         * file are in one order; the balance of that row is the day's, and when that row has none the day is left out (the
         * balance of another row of the day is not the end of the day). A day that cannot be told is left out; when that is
         * the newest day, the file's newest balance is undeterminable. A day that holds a refused row is left out, and named
         * in {@code balanceDaysLeftOut}: the refused row may be the last of that day. The other days are kept (issue #535).
         * When a refused row has no readable date its day is not known, so no day is used. A refused row on or after the
         * newest day that has a balance may hold the newest balance, so that one is undeterminable too.
         */
        ParsedFile result() {
            List<ParsedFile.Balance> days = new ArrayList<>();
            java.util.TreeSet<LocalDate> leftOut = new java.util.TreeSet<>(refusedDaysWithBalance);
            boolean undeterminable = false;
            LocalDate newestDay = null;
            for (var day : balancesByDay.entrySet()) {
                if (day.getValue().stream().anyMatch(Objects::nonNull)) {
                    newestDay = day.getKey();
                    if (refusedDays.contains(day.getKey())) {
                        leftOut.add(day.getKey());
                    }
                }
            }
            boolean hasBalances = newestDay != null || !refusedDaysWithBalance.isEmpty();
            boolean unplaced = false;
            if (hasBalances && refusedWithoutDay && !mapping.valuesOnly()) {
                undeterminable = true;
                unplaced = true;
                leftOut.clear();
            } else if (hasBalances) {
                boolean newestFirst = firstDate.isAfter(lastDate) && !wentForward;
                boolean oldestFirst = firstDate.isBefore(lastDate) && !wentBack;
                for (var day : balancesByDay.entrySet()) {
                    List<Long> values = day.getValue();
                    if (values.stream().allMatch(Objects::isNull) || refusedDays.contains(day.getKey())) {
                        continue;
                    }
                    Long end;
                    if (!values.contains(null) && new HashSet<>(values).size() == 1) {
                        end = values.get(0);
                    } else if (newestFirst) {
                        end = values.get(0);
                    } else if (oldestFirst) {
                        end = values.get(values.size() - 1);
                    } else {
                        end = null;
                    }
                    if (end != null) {
                        days.add(new ParsedFile.Balance(end, day.getKey(),
                                !mapping.valuesOnly() && (day.getKey().equals(oldestDate) || day.getKey().equals(newestDate))));
                    } else if (day.getKey().equals(newestDay)) {
                        undeterminable = true;
                    }
                }
                // A refused row on or after the newest day that has a balance may be the newest row of the file: its balance is not known.
                if (!leftOut.isEmpty() && (newestDay == null || !leftOut.last().isBefore(newestDay))
                        || !refusedDays.isEmpty() && newestDay != null && refusedDays.last().isAfter(newestDay)) {
                    undeterminable = true;
                }
            }
            ParsedFile.Balance newest = !undeterminable && !days.isEmpty() ? days.get(days.size() - 1) : null;
            return new ParsedFile(rows, List.copyOf(transactions), List.copyOf(refused), List.copyOf(head), columns, newest,
                    undeterminable, List.copyOf(days), List.copyOf(leftOut), unplaced);
        }
    }

    private static RefusalReason refusal(AmountFormatException.Reason reason) {
        return switch (reason) {
            case EMPTY -> RefusalReason.AMOUNT_EMPTY;
            case NOT_A_NUMBER -> RefusalReason.AMOUNT_NOT_A_NUMBER;
            case AMBIGUOUS -> RefusalReason.AMOUNT_AMBIGUOUS;
            case TOO_MANY_DECIMALS -> RefusalReason.AMOUNT_TOO_MANY_DECIMALS;
            case TOO_LARGE -> RefusalReason.AMOUNT_TOO_LARGE;
        };
    }

    private static final class RowRefused extends RuntimeException {
        private final RefusalReason reason;

        RowRefused(RefusalReason reason) {
            super(null, null, false, false);
            this.reason = reason;
        }
    }
}
