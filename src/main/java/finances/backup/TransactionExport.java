package finances.backup;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.DebtService;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionService.ExportCursor;
import finances.accounts.Transfer;
import finances.accounts.TransferService;
import finances.categories.Assignment;
import finances.categories.CategoryService;
import finances.categories.Split;
import finances.money.Money;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The transactions the page lists for a filter, as a CSV stream (issue #103, {@code docs/contracts/transactions-csv.md}). One batch is read
 * and written before the next is read, so a large export never sits in memory and no database connection waits on a slow browser. Nothing
 * here is written to disk or to the log: the file only ever goes to the stream it is given (hard rules 10 and 11). All batches are read
 * inside one transaction, so the file shows one committed state (issue #522, as the zip does since #217).
 */
@Service
public class TransactionExport {

    /** The column names, in order. The format is a public interface: columns are only ever added at the end. */
    public static final List<String> COLUMNS = List.of("id", "booking_date", "value_date", "account", "scope", "status", "amount",
            "amount_cents", "currency", "counterparty", "counterparty_iban", "description", "category", "split_parts", "transfer", "note",
            "delivered_counterparty", "delivered_description", "advances", "no_category_parts", "removed", "debt");

    /** Rows per read. */
    static final int BATCH = 200;

    private static final boolean[] NUMERIC = numeric();

    private final TransactionService transactions;
    private final CategoryService categories;
    private final TransferService transfers;
    private final AccountService accounts;
    private final DebtService debts;
    private final TransactionTemplate snapshot;

    public TransactionExport(TransactionService transactions, CategoryService categories, TransferService transfers, AccountService accounts,
            DebtService debts, PlatformTransactionManager manager) {
        this.snapshot = new TransactionTemplate(manager);
        this.transactions = transactions;
        this.categories = categories;
        this.transfers = transfers;
        this.accounts = accounts;
        this.debts = debts;
    }

    /**
     * Writes the file for the filter to {@code out} and flushes it; does not close {@code out}. Every batch is read inside one transaction
     * (WAL: one committed state, writers not blocked), so a change committed during the download is in the whole file or not at all. The
     * connection is held until the file is written.
     */
    public void write(TransactionFilter filter, OutputStream out) throws IOException {
        try {
            snapshot.executeWithoutResult(status -> {
                try {
                    writeInSnapshot(filter, out);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } finally {
                    // Nothing is written; the transaction only holds one committed state to read from.
                    status.setRollbackOnly();
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** As {@link #write}, for a caller that already reads inside a transaction (the data export zip, #217): it joins that one. */
    void writeInSnapshot(TransactionFilter filter, OutputStream out) throws IOException {
        Map<Long, String> scopes = new HashMap<>();
        for (boolean archived : new boolean[] {false, true}) {
            for (AccountSummary summary : accounts.list(archived)) {
                Account account = summary.account();
                scopes.put(account.id(), account.scope().code());
            }
        }
        // The account of the private-expenses source is in no list of accounts (issue #117) but its expenses are listed: scope private.
        accounts.bookkeepingAccount().ifPresent(account -> scopes.put(account.id(), account.scope().code()));
        Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        CsvWriter csv = new CsvWriter(writer);
        csv.writeByteOrderMark();
        csv.record(COLUMNS);
        ExportCursor after = null;
        while (true) {
            List<Transaction> batch = transactions.exportBatch(filter, after, BATCH);
            if (batch.isEmpty()) {
                break;
            }
            List<Long> ids = batch.stream().map(Transaction::id).toList();
            Map<Long, Assignment> assignments = categories.assignments(ids);
            Map<Long, Split> splits = categories.splits(ids);
            Map<Long, Transfer> transferViews = transfers.transfers(ids);
            Map<Long, DebtService.DebtOf> debtViews = debts.debtsOf(ids);
            for (Transaction t : batch) {
                DebtService.DebtOf debt = debtViews.get(t.id());
                csv.record(row(t, scopes.get(t.accountId()), assignments.get(t.id()), splits.get(t.id()), transferViews.get(t.id()),
                        debt == null ? "" : debt.accountName()), NUMERIC);
            }
            writer.flush();
            Transaction last = batch.get(batch.size() - 1);
            after = new ExportCursor(last.bookingDate(), last.id());
            if (batch.size() < BATCH) {
                break;
            }
        }
        writer.flush();
    }

    private static List<String> row(Transaction t, String scope, Assignment assignment, Split split, Transfer transfer, String debt) {
        boolean isTransfer = transfer != null && transfer.isTransferKind();
        String category = "";
        if (!isTransfer && split == null && assignment != null && assignment.has()) {
            category = assignment.categoryName();
        }
        String iban = t.cleanCounterpartyIban() != null ? t.cleanCounterpartyIban() : t.counterpartyIban();
        List<String> row = new ArrayList<>(COLUMNS.size());
        row.add(Long.toString(t.id()));
        row.add(t.bookingDate().toString());
        row.add(t.valueDate() == null ? "" : t.valueDate().toString());
        row.add(t.accountName());
        row.add(scope == null ? "" : scope);
        row.add(t.pending() ? "pending" : "booked");
        row.add(t.amount().plain());
        row.add(Long.toString(t.amount().cents()));
        row.add(t.amount().currency());
        row.add(t.shownCounterparty());
        row.add(iban);
        row.add(t.shownDescription());
        row.add(category);
        row.add(split == null ? "" : parts(split));
        row.add(isTransfer ? "yes" : "no");
        row.add(t.note());
        row.add(t.counterpartyName());
        row.add(t.description());
        row.add(split == null ? "" : advances(split));
        row.add(split == null ? "" : noCategoryParts(split));
        row.add(t.noLongerReported() ? "yes" : "no");
        row.add(debt);
        return row;
    }

    private static String parts(Split split) {
        return String.join("; ", split.parts().stream()
                .map(p -> p.categoryName() + ": " + Money.eur(p.amountCents()).plain())
                .toList());
    }

    /** The parts without a category (issue #258), each as its amount, joined by {@code "; "}; empty when there are none. */
    private static String noCategoryParts(Split split) {
        return String.join("; ", split.noCategory().stream().map(n -> Money.eur(n.amountCents()).plain()).toList());
    }

    /** The parts advanced for a person (issue #156), each as {@code <person>: <amount>}; empty when there are none. */
    private static String advances(Split split) {
        return String.join("; ", split.advances().stream()
                .map(a -> a.person() + ": " + Money.eur(a.amountCents()).plain())
                .toList());
    }

    /** Ids, dates, amounts, the cents and the amounts of the parts without a category (a list of numbers, issue #258) are written as they are; everything else is text and guarded. */
    private static boolean[] numeric() {
        boolean[] numeric = new boolean[COLUMNS.size()];
        for (String name : List.of("id", "booking_date", "value_date", "amount", "amount_cents", "no_category_parts")) {
            numeric[COLUMNS.indexOf(name)] = true;
        }
        return numeric;
    }
}
