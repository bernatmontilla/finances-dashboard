package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** The facts of {@link DataProblemNotifier} read from the stores (issue #319). Read only; nothing here logs. */
@Component
class DataProblemFacts implements DataProblemNotifier.Facts {

    /** The most runs of one account read: more than any streak the rule needs, and the same kept for the other sources. */
    private static final int RUNS_READ = 100;

    private final FreshnessService freshness;
    private final BankStatus bank;
    private final AccountService accounts;
    private final AfterTaxService afterTax;
    private final PrivateExpensesService privateExpenses;
    private final BusinessFixedCostsService businessFixedCosts;
    private final Clock clock;

    DataProblemFacts(FreshnessService freshness, BankStatus bank, AccountService accounts, AfterTaxService afterTax,
            PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts, Clock clock) {
        this.freshness = freshness;
        this.bank = bank;
        this.accounts = accounts;
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.businessFixedCosts = businessFixedCosts;
        this.clock = clock;
    }

    @Override
    public List<DataProblemNotifier.ConsentFact> expiringConsents(int days) {
        List<DataProblemNotifier.ConsentFact> facts = new ArrayList<>();
        for (FreshnessService.ExpiringConsent expiring : freshness.expiringConsents(days)) {
            List<String> names = new ArrayList<>();
            for (BankAccountLink link : bank.links(expiring.consent().id())) {
                if (link.linked()) {
                    accounts.find(link.accountId()).filter(account -> !account.archived()).ifPresent(account -> names.add(account.name()));
                }
            }
            facts.add(new DataProblemNotifier.ConsentFact(expiring.consent().id(), expiring.endsOn(), expiring.daysLeft(), names));
        }
        return facts;
    }

    @Override
    public List<DataProblemNotifier.BankFact> bankAccounts() {
        Instant now = Instant.now(clock);
        List<DataProblemNotifier.BankFact> facts = new ArrayList<>();
        for (Consent consent : bank.consents()) {
            if (freshness.ended(consent, now)) {
                continue; // announced as a consent, and its figures already say so
            }
            for (BankAccountLink link : bank.links(consent.id())) {
                if (!link.linked()) {
                    continue;
                }
                Account account = accounts.find(link.accountId()).orElse(null);
                if (account != null && !account.archived()) {
                    facts.add(new DataProblemNotifier.BankFact(account.id(), account.name(), bank.runsSinceLastOk(account.id(), RUNS_READ)));
                }
            }
        }
        return facts;
    }

    @Override
    public List<DataProblemNotifier.Attempt> afterTax() {
        return afterTax.recentFetches(AfterTaxStore.KEEP_FETCHES).stream()
                .map(row -> new DataProblemNotifier.Attempt(row.startedAt(), row.ok())).toList();
    }

    @Override
    public List<DataProblemNotifier.Attempt> privateExpenses() {
        return privateExpenses.recentFetches(PrivateExpensesStore.KEEP_FETCHES).stream()
                .map(row -> new DataProblemNotifier.Attempt(row.startedAt(), row.ok())).toList();
    }

    @Override
    public List<DataProblemNotifier.Attempt> businessFixedCosts() {
        return businessFixedCosts.recentFetches(BusinessFixedCostsStore.KEEP_FETCHES).stream()
                .map(row -> new DataProblemNotifier.Attempt(row.startedAt(), row.ok())).toList();
    }
}
