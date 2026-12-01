package finances.backup;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostRejection;
import finances.accounts.FixedCostService;
import finances.accounts.FixedCostTick;
import finances.accounts.KeptPrice;
import finances.accounts.Reservation;
import finances.accounts.ReservationService;
import finances.accounts.StoredBalance;
import finances.accounts.StoredFixedCostMatch;
import finances.accounts.StoredProposal;
import finances.accounts.StoredProposalCharge;
import finances.accounts.TransactionFilter;
import finances.categories.Category;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.sync.AfterTaxService;
import finances.sync.AfterTaxValue;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;

/**
 * Everything the owner can see as CSV, one file per table, in one zip (issue #163, {@code docs/contracts/data-export-csv.md}). It is for
 * reading elsewhere, never for restoring: the backup does that. Each file follows the rules of the transactions CSV (#103). The zip only
 * ever goes to the stream it is given: nothing is written to disk or to the log (hard rules 10 and 11). The big table (balances) is read in
 * batches, one written before the next is read; the others are small and are read whole.
 */
@Service
public class DataExport {

    public static final String TRANSACTIONS_ENTRY = "transactions.csv";
    public static final String ACCOUNTS_ENTRY = "accounts.csv";
    public static final String BALANCES_ENTRY = "balances.csv";
    public static final String CATEGORIES_ENTRY = "categories.csv";
    public static final String RULES_ENTRY = "rules.csv";
    public static final String RESERVATIONS_ENTRY = "reservations.csv";
    public static final String FIXED_COSTS_ENTRY = "fixed_costs.csv";
    public static final String AFTER_TAX_VALUES_ENTRY = "after_tax_values.csv";
    public static final String AFTER_TAX_RESERVED_ENTRY = "after_tax_reserved.csv";
    public static final String FIXED_COST_PAID_ENTRY = "fixed_cost_paid.csv";
    public static final String FIXED_COST_UNPAID_ENTRY = "fixed_cost_unpaid.csv";
    public static final String FIXED_COST_SKIPPED_ENTRY = "fixed_cost_skipped.csv";
    public static final String FIXED_COST_MATCHES_ENTRY = "fixed_cost_matches.csv";
    public static final String FIXED_COST_PRICES_KEPT_ENTRY = "fixed_cost_prices_kept.csv";
    public static final String FIXED_COST_PROPOSALS_ENTRY = "fixed_cost_proposals.csv";
    public static final String FIXED_COST_PROPOSAL_CHARGES_ENTRY = "fixed_cost_proposal_charges.csv";
    public static final String FIXED_COST_REJECTIONS_ENTRY = "fixed_cost_rejections.csv";

    /** The entries, in the order they are written. */
    public static final List<String> ENTRIES = List.of(TRANSACTIONS_ENTRY, ACCOUNTS_ENTRY, BALANCES_ENTRY, CATEGORIES_ENTRY, RULES_ENTRY,
            RESERVATIONS_ENTRY, FIXED_COSTS_ENTRY, AFTER_TAX_VALUES_ENTRY, AFTER_TAX_RESERVED_ENTRY, FIXED_COST_PAID_ENTRY,
            FIXED_COST_UNPAID_ENTRY, FIXED_COST_SKIPPED_ENTRY, FIXED_COST_MATCHES_ENTRY, FIXED_COST_PRICES_KEPT_ENTRY,
            FIXED_COST_PROPOSALS_ENTRY, FIXED_COST_PROPOSAL_CHARGES_ENTRY, FIXED_COST_REJECTIONS_ENTRY);

    // The column names are a public interface: columns are only ever added at the end.
    public static final List<String> ACCOUNT_COLUMNS = List.of("id", "name", "scope", "kind", "source", "iban", "currency", "archived");
    public static final List<String> BALANCE_COLUMNS = List.of("id", "account_id", "account", "balance_date", "amount", "amount_cents",
            "currency", "entered_at", "balance_type", "as_of", "as_of_basis");
    public static final List<String> CATEGORY_COLUMNS = List.of("id", "name", "scope", "archived");
    public static final List<String> RULE_COLUMNS = List.of("id", "position", "category_id", "category", "counterparty", "counterparty_iban",
            "description_words", "account_id", "account", "scope", "direction");
    public static final List<String> RESERVATION_COLUMNS = List.of("id", "name", "scope", "amount", "amount_cents", "currency", "due_date",
            "yearly", "status", "closed_at", "transaction_id", "follows_id", "created_at", "changed_at", "anchor_date", "anchor_amount",
            "anchor_cents");
    public static final List<String> FIXED_COST_COLUMNS = List.of("id", "name", "scope", "amount", "amount_cents", "currency", "rhythm",
            "first_due", "counterparty", "counterparty_iban", "account_id", "account", "paused_at", "ended_on", "created_at", "changed_at");
    public static final List<String> AFTER_TAX_VALUE_COLUMNS = List.of("id", "received_at", "as_of", "available", "available_cents",
            "gross_balance", "gross_balance_cents", "currency", "mismatch");
    public static final List<String> AFTER_TAX_RESERVED_COLUMNS = List.of("value_id", "position", "label", "amount", "amount_cents",
            "currency");
    public static final List<String> FIXED_COST_PAID_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "ticked_at");
    public static final List<String> FIXED_COST_UNPAID_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "unticked_at");
    public static final List<String> FIXED_COST_SKIPPED_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "skipped_at");
    public static final List<String> FIXED_COST_MATCH_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "transaction_id",
            "matched_at");
    public static final List<String> FIXED_COST_PRICE_KEPT_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "transaction_id", "amount",
            "amount_cents", "currency", "kept_at");
    public static final List<String> FIXED_COST_PROPOSAL_COLUMNS = List.of("id", "name", "scope", "counterparty", "counterparty_iban",
            "amount", "amount_cents", "currency", "rhythm", "first_due", "latest_booked", "detected_at");
    public static final List<String> FIXED_COST_PROPOSAL_CHARGE_COLUMNS = List.of("proposal_id", "transaction_id");
    public static final List<String> FIXED_COST_REJECTION_COLUMNS = List.of("id", "scope", "name", "counterparty_iban", "amount",
            "amount_cents", "currency", "rejected_at");

    /** The columns of each file, by entry name. */
    public static final Map<String, List<String>> COLUMNS = Map.ofEntries(
            Map.entry(TRANSACTIONS_ENTRY, TransactionExport.COLUMNS),
            Map.entry(ACCOUNTS_ENTRY, ACCOUNT_COLUMNS),
            Map.entry(BALANCES_ENTRY, BALANCE_COLUMNS),
            Map.entry(CATEGORIES_ENTRY, CATEGORY_COLUMNS),
            Map.entry(RULES_ENTRY, RULE_COLUMNS),
            Map.entry(RESERVATIONS_ENTRY, RESERVATION_COLUMNS),
            Map.entry(FIXED_COSTS_ENTRY, FIXED_COST_COLUMNS),
            Map.entry(AFTER_TAX_VALUES_ENTRY, AFTER_TAX_VALUE_COLUMNS),
            Map.entry(AFTER_TAX_RESERVED_ENTRY, AFTER_TAX_RESERVED_COLUMNS),
            Map.entry(FIXED_COST_PAID_ENTRY, FIXED_COST_PAID_COLUMNS),
            Map.entry(FIXED_COST_UNPAID_ENTRY, FIXED_COST_UNPAID_COLUMNS),
            Map.entry(FIXED_COST_SKIPPED_ENTRY, FIXED_COST_SKIPPED_COLUMNS),
            Map.entry(FIXED_COST_MATCHES_ENTRY, FIXED_COST_MATCH_COLUMNS),
            Map.entry(FIXED_COST_PRICES_KEPT_ENTRY, FIXED_COST_PRICE_KEPT_COLUMNS),
            Map.entry(FIXED_COST_PROPOSALS_ENTRY, FIXED_COST_PROPOSAL_COLUMNS),
            Map.entry(FIXED_COST_PROPOSAL_CHARGES_ENTRY, FIXED_COST_PROPOSAL_CHARGE_COLUMNS),
            Map.entry(FIXED_COST_REJECTIONS_ENTRY, FIXED_COST_REJECTION_COLUMNS));

    /** Balance rows per read. */
    static final int BATCH = 200;

    private static final String EUR = "EUR";
    private static final List<String> NUMERIC_NAMES = List.of("id", "position", "balance_date", "amount", "amount_cents", "entered_at",
            "as_of", "due_date", "closed_at", "created_at", "changed_at", "anchor_date", "anchor_amount", "anchor_cents", "first_due",
            "paused_at", "ended_on", "received_at", "available", "available_cents", "gross_balance", "gross_balance_cents", "month", "ticked_at", "unticked_at",
            "skipped_at", "matched_at", "kept_at", "latest_booked", "detected_at", "rejected_at");

    private final AccountService accounts;
    private final CategoryService categories;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final AfterTaxService afterTax;
    private final TransactionExport transactions;
    private final Clock clock;

    public DataExport(AccountService accounts, CategoryService categories, ReservationService reservations, FixedCostService fixedCosts,
            FixedCostProposalService proposals, AfterTaxService afterTax, TransactionExport transactions, Clock clock) {
        this.accounts = accounts;
        this.categories = categories;
        this.reservations = reservations;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.afterTax = afterTax;
        this.transactions = transactions;
        this.clock = clock;
    }

    public String fileName() {
        return "finances-export-" + accounts.today() + ".zip";
    }

    /** Writes the zip to {@code out} and flushes it; does not close {@code out}. A failure half way leaves a broken zip, never a whole one. */
    public void write(OutputStream out) throws IOException {
        FileTime now = FileTime.from(Instant.now(clock));
        ZipOutputStream zip = new ZipOutputStream(out);

        entry(zip, TRANSACTIONS_ENTRY, now);
        transactions.write(TransactionFilter.none(), zip);
        zip.closeEntry();

        List<Account> every = new ArrayList<>(accounts.everyAccount());
        every.sort(Comparator.comparingLong(Account::id));
        Map<Long, String> accountNames = new HashMap<>();
        every.forEach(account -> accountNames.put(account.id(), account.name()));
        List<Category> allCategories = categories.categories();
        Map<Long, String> categoryNames = new HashMap<>();
        allCategories.forEach(category -> categoryNames.put(category.id(), category.name()));

        table(zip, ACCOUNTS_ENTRY, now, csv -> {
            for (Account a : every) {
                csv.row(List.of(Long.toString(a.id()), a.name(), a.scope().code(), a.kind().code(), a.source().code(), text(a.iban()), EUR,
                        yesNo(a.archived())));
            }
        });
        table(zip, BALANCES_ENTRY, now, csv -> {
            Long after = null;
            while (true) {
                List<StoredBalance> batch = accounts.balanceBatch(after, BATCH);
                for (StoredBalance b : batch) {
                    csv.row(List.of(Long.toString(b.id()), Long.toString(b.accountId()), name(accountNames, b.accountId()), b.date().toString(),
                            b.amount().plain(), Long.toString(b.amount().cents()), b.amount().currency(), b.enteredAt().toString(),
                            text(b.type()), b.asOf() == null ? "" : b.asOf().toString(), b.basis() == null ? "" : b.basis().code()));
                }
                csv.flush();
                if (batch.size() < BATCH) {
                    break;
                }
                after = batch.get(batch.size() - 1).id();
            }
        });
        table(zip, CATEGORIES_ENTRY, now, csv -> {
            for (Category c : allCategories.stream().sorted(Comparator.comparingLong(Category::id)).toList()) {
                csv.row(List.of(Long.toString(c.id()), c.name(), c.scope() == null ? "" : c.scope().code(), yesNo(c.archived())));
            }
        });
        table(zip, RULES_ENTRY, now, csv -> {
            for (CategoryRule r : categories.rules()) {
                csv.row(List.of(Long.toString(r.id()), Integer.toString(r.position()), Long.toString(r.categoryId()),
                        name(categoryNames, r.categoryId()), text(r.counterparty()), text(r.counterpartyIban()), text(r.descriptionWords()),
                        r.accountId() == null ? "" : r.accountId().toString(), r.accountId() == null ? "" : name(accountNames, r.accountId()),
                        r.scope() == null ? "" : r.scope().code(),
                        r.direction() == null ? "" : r.direction().name().toLowerCase(java.util.Locale.ROOT)));
            }
        });
        table(zip, RESERVATIONS_ENTRY, now, csv -> {
            for (Reservation r : reservations.all()) {
                csv.row(List.of(Long.toString(r.id()), r.name(), r.scope().code(), r.amount().plain(), Long.toString(r.amount().cents()),
                        r.amount().currency(), r.dueDate().toString(), yesNo(r.yearly()), r.isOpen() ? "open" : "closed",
                        moment(r.closedAt()), id(r.transactionId()), id(r.followsId()), moment(r.createdAt()), moment(r.changedAt()),
                        r.anchorDate().toString(), r.anchorAmount().plain(), Long.toString(r.anchorAmount().cents())));
            }
        });
        table(zip, FIXED_COSTS_ENTRY, now, csv -> {
            for (FixedCost f : fixedCosts.all()) {
                csv.row(List.of(Long.toString(f.id()), f.name(), f.scope().code(), f.amount().plain(), Long.toString(f.amount().cents()),
                        f.amount().currency(), f.rhythm().code(), f.firstDue().toString(), text(f.counterpartyName()),
                        text(f.counterpartyIban()), id(f.accountId()), f.accountId() == null ? "" : name(accountNames, f.accountId()),
                        moment(f.pausedAt()), date(f.endedOn()), moment(f.createdAt()), moment(f.changedAt())));
            }
        });
        List<AfterTaxValue> values = afterTax.history().stream().sorted(Comparator.comparingLong(AfterTaxValue::id)).toList();
        table(zip, AFTER_TAX_VALUES_ENTRY, now, csv -> {
            for (AfterTaxValue v : values) {
                csv.row(List.of(Long.toString(v.id()), v.receivedAt().toString(), v.asOf().toString(), v.available().plain(),
                        Long.toString(v.availableCents()), v.hasGross() ? v.gross().plain() : "",
                        v.hasGross() ? Long.toString(v.grossBalanceCents()) : "", EUR, yesNo(v.mismatch())));
            }
        });
        table(zip, AFTER_TAX_RESERVED_ENTRY, now, csv -> {
            for (AfterTaxValue v : values) {
                int position = 0;
                for (AfterTaxValue.Reserved line : v.reserved()) {
                    csv.row(List.of(Long.toString(v.id()), Integer.toString(position++), line.label(), line.amount().plain(),
                            Long.toString(line.amountCents()), EUR));
                }
            }
        });
        Map<Long, String> fixedCostNames = new HashMap<>();
        fixedCosts.all().forEach(cost -> fixedCostNames.put(cost.id(), cost.name()));
        monthTable(zip, FIXED_COST_PAID_ENTRY, now, fixedCosts.ticks(), fixedCostNames);
        monthTable(zip, FIXED_COST_UNPAID_ENTRY, now, fixedCosts.unticks(), fixedCostNames);
        monthTable(zip, FIXED_COST_SKIPPED_ENTRY, now, fixedCosts.skips(), fixedCostNames);
        table(zip, FIXED_COST_MATCHES_ENTRY, now, csv -> {
            for (StoredFixedCostMatch m : fixedCosts.links()) {
                csv.row(List.of(Long.toString(m.fixedCostId()), name(fixedCostNames, m.fixedCostId()), m.month().toString(),
                        Long.toString(m.transactionId()), moment(m.matchedAt())));
            }
        });
        table(zip, FIXED_COST_PRICES_KEPT_ENTRY, now, csv -> {
            for (KeptPrice k : fixedCosts.keptPrices()) {
                csv.row(List.of(Long.toString(k.fixedCostId()), name(fixedCostNames, k.fixedCostId()), Long.toString(k.transactionId()),
                        k.amount() == null ? "" : k.amount().plain(), k.amount() == null ? "" : Long.toString(k.amount().cents()), EUR,
                        moment(k.keptAt())));
            }
        });
        table(zip, FIXED_COST_PROPOSALS_ENTRY, now, csv -> {
            for (StoredProposal p : proposals.storedProposals()) {
                csv.row(List.of(Long.toString(p.id()), p.name(), p.scope().code(), text(p.counterpartyName()), text(p.counterpartyIban()),
                        p.amount().plain(), Long.toString(p.amount().cents()), p.amount().currency(), p.rhythm().code(),
                        p.firstDue().toString(), p.latestBooked().toString(), moment(p.detectedAt())));
            }
        });
        table(zip, FIXED_COST_PROPOSAL_CHARGES_ENTRY, now, csv -> {
            for (StoredProposalCharge c : proposals.storedCharges()) {
                csv.row(List.of(Long.toString(c.proposalId()), Long.toString(c.transactionId())));
            }
        });
        table(zip, FIXED_COST_REJECTIONS_ENTRY, now, csv -> {
            for (FixedCostRejection r : proposals.rejections().stream().sorted(Comparator.comparingLong(FixedCostRejection::id)).toList()) {
                csv.row(List.of(Long.toString(r.id()), r.scope().code(), r.name(), text(r.counterpartyIban()), r.amount().plain(),
                        Long.toString(r.amount().cents()), r.amount().currency(), moment(r.rejectedAt())));
            }
        });

        zip.finish();
        zip.flush();
    }

    /** A file of the owner's answers about a month of a fixed cost: the fixed cost, its name, the month and when. */
    private void monthTable(ZipOutputStream zip, String entry, FileTime now, List<FixedCostTick> ticks, Map<Long, String> fixedCostNames)
            throws IOException {
        table(zip, entry, now, csv -> {
            for (FixedCostTick t : ticks) {
                csv.row(List.of(Long.toString(t.fixedCostId()), name(fixedCostNames, t.fixedCostId()), t.month().toString(), moment(t.at())));
            }
        });
    }

    // ----- one file

    private interface Rows {
        void write(Table csv) throws IOException;
    }

    private void table(ZipOutputStream zip, String name, FileTime now, Rows rows) throws IOException {
        entry(zip, name, now);
        Writer writer = new OutputStreamWriter(zip, StandardCharsets.UTF_8);
        CsvWriter csv = new CsvWriter(writer);
        csv.writeByteOrderMark();
        List<String> columns = COLUMNS.get(name);
        csv.record(columns);
        rows.write(new Table(csv, writer, numeric(columns)));
        writer.flush();
        zip.closeEntry();
    }

    private static void entry(ZipOutputStream zip, String name, FileTime now) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setLastModifiedTime(now);
        zip.putNextEntry(entry);
    }

    /** The writer of one file: the writer of the entry is flushed, never closed, because closing it would close the zip. */
    private record Table(CsvWriter csv, Writer writer, boolean[] numeric) {
        void row(List<String> fields) throws IOException {
            csv.record(fields, numeric);
        }

        void flush() throws IOException {
            writer.flush();
        }
    }

    /** Ids, dates, moments, amounts and cents are written as they are; everything else is text and guarded. */
    private static boolean[] numeric(List<String> columns) {
        boolean[] numeric = new boolean[columns.size()];
        for (int i = 0; i < numeric.length; i++) {
            String column = columns.get(i);
            numeric[i] = NUMERIC_NAMES.contains(column) || column.endsWith("_id");
        }
        return numeric;
    }

    // ----- field values

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String yesNo(boolean value) {
        return value ? "yes" : "no";
    }

    private static String id(Long value) {
        return value == null ? "" : value.toString();
    }

    private static String moment(Instant value) {
        return value == null ? "" : value.toString();
    }

    private static String date(LocalDate value) {
        return value == null ? "" : value.toString();
    }

    private static String name(Map<Long, String> names, long id) {
        return text(names.get(id));
    }
}
