package finances.importing;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.DeliveryReport;
import finances.accounts.FixedCostProposalService;
import finances.accounts.IncomeProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.ImportedBalances;
import finances.accounts.Kind;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.categories.CategoryService;
import finances.money.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Imports the CSV file of a bank export into an account whose source is {@code csv}. Everything is
 * stored through {@link TransactionService#deliver}, so the same file twice adds nothing (docs/decisions/9-csv-import.md).
 * The file is never stored; only the mapping (settings and column numbers) is kept per account.
 * Nothing is logged: not a row, an amount, a counterparty or an IBAN (hard rule 11).
 */
@Service
public class CsvImportService {

    private static final Logger LOG = LoggerFactory.getLogger(CsvImportService.class);

    /** How many data rows decide whether a saved mapping fits a file. */
    static final int FIT_ROWS = 60;

    private final AccountService accounts;
    private final TransactionService transactions;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final IncomeProposalService incomeProposals;
    private final CleaningService cleaning;
    private final TransferService transfers;
    private final CategoryService categories;
    private final JdbcClient jdbc;
    private final Clock clock;

    public CsvImportService(AccountService accounts, TransactionService transactions, FixedCostService fixedCosts,
            FixedCostProposalService proposals, IncomeProposalService incomeProposals, CleaningService cleaning, TransferService transfers, CategoryService categories, JdbcClient jdbc, Clock clock) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.incomeProposals = incomeProposals;
        this.cleaning = cleaning;
        this.transfers = transfers;
        this.categories = categories;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The account that a file can be imported into: it exists, is fed by CSV files and is not archived. */
    public Account importable(long accountId) {
        Account account = accounts.get(accountId);
        if (account.source() != Source.CSV) {
            throw new CsvImportException(CsvImportException.Reason.NOT_CSV_ACCOUNT);
        }
        if (account.archived()) {
            throw new AccountException(AccountException.Reason.ARCHIVED);
        }
        return account;
    }

    // ----- the mapping

    /** The mapping saved for the account at its last import, if it can still be read. */
    public Optional<CsvMapping> savedMapping(long accountId) {
        return jdbc.sql("select settings from csv_mapping where account_id = ?")
                .param(accountId)
                .query(String.class)
                .optional()
                .flatMap(text -> {
                    try {
                        return Optional.of(CsvMapping.fromText(text));
                    } catch (CsvImportException e) {
                        return Optional.empty();
                    }
                });
    }

    /**
     * The mapping to offer for a file: the one saved for the account when it fits the file (its columns
     * exist and its date format reads the first rows), otherwise a proposal from the file itself.
     */
    public CsvMapping propose(long accountId, byte[] file) {
        boolean investment = accounts.get(accountId).kind() == Kind.INVESTMENT;
        Optional<CsvMapping> saved = savedMapping(accountId);
        // A saved mapping of values belongs to an investment account: after a change of kind it fits nothing (issue #280).
        if (saved.isPresent() && (investment || !saved.get().valuesOnly()) && fits(saved.get(), file)) {
            return saved.get();
        }
        CsvMapping detected = CsvDetector.detect(file);
        if (investment) {
            return asValuesFile(detected, columnsOf(detected, file));
        }
        // A file of a date and a balance on an account that is not an investment is no file of values: leave the column unmapped, so
        // the preview opens and asks for the amount, as it did before values files existed (issue #280).
        if (detected.valuesOnly()) {
            CsvMapping.Builder b = detected.toBuilder();
            b.balance = -1;
            return b.build();
        }
        return detected;
    }

    /** The number of columns of the widest of the first rows of a file, read with the delimiter and encoding of the mapping. */
    private static int columnsOf(CsvMapping mapping, byte[] file) {
        String text = CsvFile.decode(file, mapping.encoding());
        return CsvFile.head(text, mapping.delimiter()).stream().mapToInt(List::size).max().orElse(0);
    }

    /**
     * A file of an investment account that holds nothing but a date and one number is a file of values (issue #280), not a list of
     * transactions: the number is read as the value of the account on that date. Any other column keeps the file a list of
     * transactions, one the detector did not map as well (a third column of numbers without a known header); the owner can change
     * either way in the preview.
     *
     * @param columns the number of columns of the widest row of the file
     */
    private static CsvMapping asValuesFile(CsvMapping detected, int columns) {
        if (columns != 2 || detected.date() < 0 || detected.amount() < 0 || detected.balance() >= 0 || detected.debit() >= 0
                || detected.credit() >= 0 || detected.name() >= 0 || detected.iban() >= 0 || detected.description() >= 0
                || detected.reference() >= 0) {
            return detected;
        }
        CsvMapping.Builder b = detected.toBuilder();
        b.balance = detected.amount();
        b.amount = -1;
        return b.build();
    }

    /** A file of values is for an account of kind investment only: another account would store a balance a day from it (issue #280). */
    private void requireValuesAccount(long accountId, CsvMapping mapping) {
        if (mapping.valuesOnly() && accounts.get(accountId).kind() != Kind.INVESTMENT) {
            throw new CsvImportException(CsvImportException.Reason.MAPPING_INCOMPLETE);
        }
    }

    private boolean fits(CsvMapping mapping, byte[] file) {
        if (!mapping.isComplete()) {
            return false;
        }
        if (mapping.highestColumn() >= columnsOf(mapping, file)) {
            return false;
        }
        // Only the first rows: the full parse happens once, for the preview.
        ParsedFile parsed = CsvFile.parseHead(file, mapping, accounts.today(), FIT_ROWS);
        return parsed.rows() > 0 && parsed.refused().size() < parsed.rows();
    }

    public void saveMapping(long accountId, CsvMapping mapping) {
        jdbc.sql("""
                        insert into csv_mapping (account_id, settings, updated_at) values (?, ?, ?)
                        on conflict (account_id) do update set settings = excluded.settings, updated_at = excluded.updated_at
                        """)
                .params(accountId, mapping.toText(), Instant.now(clock).toString())
                .update();
    }

    // ----- reading and importing

    /** The first records of the file as the mapping's delimiter and encoding read them (a header row included). */
    public List<List<String>> head(byte[] file, CsvMapping mapping) {
        return CsvFile.head(CsvFile.decode(file, mapping.encoding()), mapping.delimiter());
    }

    /** What the file would give with this mapping for the account, without storing anything. */
    public ParsedFile preview(long accountId, byte[] file, CsvMapping mapping) {
        requireValuesAccount(accountId, mapping);
        return CsvFile.parse(file, mapping, accounts.today(), conflictsIn(accountId));
    }

    /**
     * What to warn about before this parsed file is imported with this mapping: the same file read with another
     * mapping than the saved one may be stored a second time, and a file with only positive amounts on a current
     * account is stored as money coming in. Nothing is stored here.
     */
    public ImportCheck check(long accountId, CsvMapping mapping, ParsedFile parsed) {
        int stored = 0;
        Optional<CsvMapping> saved = savedMapping(accountId);
        if (saved.isPresent() && !sameIdentity(saved.get(), mapping) && !parsed.transactions().isEmpty()) {
            LocalDate first = parsed.transactions().stream().map(DeliveredTransaction::bookingDate).min(LocalDate::compareTo).orElseThrow();
            LocalDate last = parsed.transactions().stream().map(DeliveredTransaction::bookingDate).max(LocalDate::compareTo).orElseThrow();
            stored = jdbc.sql("select count(*) from transactions where account_id = ? and booking_date >= ? and booking_date <= ?")
                    .params(accountId, first.toString(), last.toString())
                    .query(Integer.class)
                    .single();
        }
        boolean allIncoming = mapping.amount() >= 0 && mapping.debit() < 0 && mapping.credit() < 0
                && accounts.get(accountId).kind() == Kind.CURRENT
                && !parsed.transactions().isEmpty()
                && parsed.transactions().stream().noneMatch(t -> t.amountCents() < 0);
        return new ImportCheck(stored, allIncoming);
    }

    /** True when both mappings give a transaction the same identity: the same columns and conventions for what its fingerprint or reference is made of. */
    private static boolean sameIdentity(CsvMapping a, CsvMapping b) {
        return a.reference() == b.reference() && a.name() == b.name() && a.iban() == b.iban()
                && a.description() == b.description() && a.amount() == b.amount() && a.debit() == b.debit()
                && a.credit() == b.credit() && a.date() == b.date() && a.dateFormat().equals(b.dateFormat())
                && a.encoding().equals(b.encoding()) && a.decimal() == b.decimal();
    }

    /**
     * A row whose reference is already stored for the account with another booking date or amount.
     * The store identifies a transaction by its reference, so delivering it would rewrite the earlier one.
     */
    private Predicate<DeliveredTransaction> conflictsIn(long accountId) {
        return t -> jdbc.sql("select booking_date, amount_cents from transactions where account_id = ? and reference = ?")
                .params(accountId, t.reference().strip())
                .query((rs, n) -> !rs.getString(1).equals(t.bookingDate().toString()) || rs.getLong(2) != t.amountCents())
                .optional()
                .orElse(false);
    }

    /**
     * Imports the file into the account and saves the mapping. The rows that can be read are delivered
     * to the transactions store in one batch; the others are listed with their reasons. A file with no
     * readable row stores nothing (not even a delivery time).
     *
     * @throws CsvImportException {@code NOT_CSV_ACCOUNT}, {@code MAPPING_INCOMPLETE}
     */
    public ImportReport importFile(long accountId, byte[] file, CsvMapping mapping) {
        return importFile(accountId, file, mapping, false);
    }

    /**
     * As {@link #importFile(long, byte[], CsvMapping)}; {@code confirmed} says the owner saw the warning that the
     * rows may be stored a second time (see {@link #check}).
     *
     * @throws CsvImportException {@code CONFIRMATION_REQUIRED} when that warning applies and {@code confirmed} is false;
     *         nothing is stored then
     */
    public ImportReport importFile(long accountId, byte[] file, CsvMapping mapping, boolean confirmed) {
        importable(accountId);
        return importParsed(accountId, preview(accountId, file, mapping), mapping, confirmed);
    }

    /**
     * Stores what {@link #preview} gave, so a page that has shown the preview reads the file only once.
     *
     * @throws CsvImportException {@code CONFIRMATION_REQUIRED}, as for {@link #importFile(long, byte[], CsvMapping, boolean)}
     */
    public ImportReport importParsed(long accountId, ParsedFile parsed, CsvMapping mapping, boolean confirmed) {
        importable(accountId);
        requireValuesAccount(accountId, mapping);
        if (!confirmed && check(accountId, mapping, parsed).needsConfirmation()) {
            throw new CsvImportException(CsvImportException.Reason.CONFIRMATION_REQUIRED);
        }

        DeliveryReport delivery = new DeliveryReport(0, 0, 0, 0);
        if (!parsed.transactions().isEmpty()) {
            delivery = transactions.deliver(accountId, Source.CSV, parsed.transactions());
            deriveCleanFields();
            if (delivery.added() > 0 || delivery.updated() > 0) {
                matchFixedCosts();
            }
        }
        if (!parsed.transactions().isEmpty() || mapping.valuesOnly() && !parsed.dailyBalances().isEmpty()) {
            saveMapping(accountId, mapping); // a mapping that read nothing is not worth offering again
        }

        BalanceResult balance = BalanceResult.NONE;
        int daysAdded = 0;
        int daysKept = 0;
        int daysCompleted = 0;
        int daysRemoved = 0;
        if (mapping.balance() >= 0) {
            if (!parsed.dailyBalances().isEmpty()) {
                ImportedBalances recorded = accounts.recordImportedBalances(accountId, parsed.dailyBalances().stream()
                        .map(b -> new ImportedBalances.Day(Money.ofCents(b.cents()), b.date(), b.partial())).toList());
                balance = BalanceResult.valueOf(recorded.newest().name());
                daysAdded = recorded.added();
                daysKept = recorded.kept();
                daysCompleted = recorded.completed();
                daysRemoved = recorded.removed();
            }
            if (parsed.balanceUndeterminable()) {
                balance = BalanceResult.NOT_DETERMINABLE; // the newest day cannot be told, whatever the older days gave
            }
        }
        List<RefusedRow> refused = parsed.refused();
        int refusedTotal = refused.size() + delivery.refused();
        return new ImportReport(parsed.rows(), delivery.added(), delivery.updated(), delivery.known(), refusedTotal,
                refused.size() > ImportReport.LISTED ? refused.subList(0, ImportReport.LISTED) : refused, balance, daysAdded, daysKept, daysCompleted, daysRemoved,
                mapping.balance() >= 0 && parsed.balanceDaysLeftOut().size() > ImportReport.LISTED ? parsed.balanceDaysLeftOut().subList(0, ImportReport.LISTED)
                        : mapping.balance() >= 0 ? parsed.balanceDaysLeftOut() : List.of(),
                mapping.balance() >= 0 && parsed.balanceDaysUnplaced());
    }

    /**
     * Fills in the clean fields of rows that have none (issue #81), whatever this file added, and lets the category rules look at the
     * new rows (issue #88): a failure here must not fail the import.
     */
    private void deriveCleanFields() {
        try {
            cleaning.rederive();
        } catch (RuntimeException e) {
            LOG.warn("Deriving clean transaction fields failed: {}", e.getClass().getSimpleName());
        }
        try {
            transfers.recognise();
        } catch (RuntimeException e) {
            LOG.warn("Recognising transfers failed: {}", e.getClass().getSimpleName());
        }
        try {
            categories.categoriseNew();
        } catch (RuntimeException e) {
            LOG.warn("Categorising transactions failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Marks the fixed costs the stored rows pay (issue #63). The rows are stored already, so a failure here must not fail the
     * import: it is logged by its class only (hard rule 11) and the next delivery tries again.
     */
    private void matchFixedCosts() {
        try {
            fixedCosts.matchPayments();
        } catch (RuntimeException e) {
            LOG.warn("Matching fixed costs failed: {}", e.getClass().getSimpleName());
        }
        try {
            proposals.detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing fixed costs failed: {}", e.getClass().getSimpleName());
        }
        try {
            incomeProposals.detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing income sources failed: {}", e.getClass().getSimpleName());
        }
    }
}
