package finances.web;

import finances.accounts.FixedCostBasis;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeSource;
import finances.money.Freshness;
import finances.money.Money;
import finances.sync.FreshnessService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the income page shows (issue #118): the figures come from {@code IncomeService}; this class only formats them and picks message
 * keys. It adds and subtracts no amounts (it only reads the sign of a difference the service worked out), and nothing here logs.
 */
final class IncomeViews {

    private IncomeViews() {
    }

    /** One incoming transaction. {@code counterparty} is null when it has none; {@code linkMonths} are the months a hand link may name. */
    record ReceivedRow(long id, String date, String counterparty, long accountId, String accountName, String amount, boolean byHand,
            List<String> linkMonths) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        /** The months of {@code linkMonths} with the words the page shows (issue #826). */
        public List<MonthChoice> linkChoices() {
            return MonthChoice.of(linkMonths);
        }
    }

    /**
     * One source this month. {@code expected} is null when nothing is expected; {@code expectedPlain} is the typed form of an irregular
     * source's expected amount ({@code ""} for none). {@code difference} is how far received is from expected, without a sign; {@code differenceCode} says which way:
     * {@code above}, {@code below} or {@code even}.
     */
    record SourceRow(long id, String name, boolean repeating, String amount, String rhythmKey, String payer, String expected,
            String expectedPlain, String received, String difference, String differenceCode, List<ReceivedRow> rows, boolean builtIn, Integer percent,
            boolean pausedThisMonth, boolean pausedNow) {

        /** A source that is not paused. */
        SourceRow(long id, String name, boolean repeating, String amount, String rhythmKey, String payer, String expected, String expectedPlain,
                String received, String difference, String differenceCode, List<ReceivedRow> rows, boolean builtIn, Integer percent) {
            this(id, name, repeating, amount, rhythmKey, payer, expected, expectedPlain, received, difference, differenceCode, rows, builtIn, percent,
                    false, false);
        }

        /** A repeating source of the owner's can be paused (issue #168): not the built-in one, not one that is paused already. */
        public boolean canPause() {
            return repeating && !builtIn && !pausedNow;
        }

        public boolean hasExpected() {
            return expected != null;
        }

        /** The bar is drawn only when something is expected: a share of nothing is no picture (issue #313). */
        public boolean hasBar() {
            return percent != null;
        }

        /** How much of the bar is filled, as a whole percent from 0 to 100: more than expected shows a full bar and the word, never a longer one. */
        public int bar() {
            return percent == null ? 0 : Math.max(0, Math.min(100, percent));
        }

        public boolean hasPayer() {
            return payer != null;
        }

        public boolean hasRows() {
            return !rows.isEmpty();
        }

        /** Nothing expected and nothing received: "as expected" would say nothing, so the difference is left out. */
        public boolean showsDifference() {
            return hasExpected() || !differenceCode.equals("even");
        }

        /** The message key of the difference's sentence. */
        public String differenceKey() {
            return "income.difference." + differenceCode;
        }
    }

    /** What a source can be picked as, in the link form of an other-income row. */
    record SourceOption(long id, String name) {
    }

    record Totals(String expected, String received, String other, String all) {
    }

    /** What the received figures rest on (hard rule 9): the least current delivery involved and, when one is stale, why. */
    record Basis(AccountViews.DeliveryView delivery, AccountViews.StaleView stale) {
    }

    record MonthView(String month, String previous, String next, String current, List<SourceRow> sources, List<ReceivedRow> other,
            List<ReceivedRow> categorised, List<SourceOption> options, Totals totals, Basis basis, boolean hasSources) {

        public boolean hasOther() {
            return !other.isEmpty();
        }

        /** Some incoming money of the month has a category and counts as a refund of it (issue #244). */
        public boolean hasCategorised() {
            return !categorised.isEmpty();
        }

        /** Whether any source can be picked in the link form: the built-in source (issue #296) takes no link. */
        public boolean hasOptions() {
            return !options.isEmpty();
        }

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean showsCurrent() {
            return !month.equals(current);
        }

        /** {@code December 2026} for the heading; {@code month} stays the URL and form value (issue #826). */
        public String monthText() {
            return DateText.monthAndYear(YearMonth.parse(month));
        }

        public String previousText() {
            return DateText.monthAndYear(YearMonth.parse(previous));
        }

        public String nextText() {
            return DateText.monthAndYear(YearMonth.parse(next));
        }
    }

    /**
     * A proposal (issue #167, #530): what incoming money suggests. {@code latestBooked} is the booking date of its latest payment, its age
     * (hard rule 9). A repeating one has a {@code rhythmKey}; an irregular one has none and says in how many {@code months} it paid.
     */
    record ProposalRow(long id, String name, String amount, String rhythmKey, int charges, String latestBooked, List<ChargeRow> chargeList,
            boolean irregular, int months) {

        public boolean hasChargeList() {
            return !chargeList.isEmpty();
        }
    }

    /** One payment of a proposal's run: its booking date, the amount received and the account it was booked on. */
    record ChargeRow(String booked, String amount, String account) {
    }

    /** A rejected proposal, kept until the owner undoes it. */
    record RejectionRow(long id, String name, String amount) {
    }

    static ProposalRow proposalRow(finances.accounts.IncomeProposal proposal, List<finances.accounts.IncomeProposalCharge> charges,
            LocalDate today) {
        boolean irregular = proposal.kind() == finances.accounts.IncomeKind.IRREGULAR;
        int months = (int) charges.stream().map(c -> YearMonth.from(c.bookingDate())).distinct().count();
        return new ProposalRow(proposal.id(), proposal.name(), proposal.amount().format(),
                irregular ? null : "rhythm." + proposal.rhythm().code(), proposal.charges(), DateText.longDate(proposal.latestBooked()),
                charges.stream().map(c -> new ChargeRow(DateText.shortDate(c.bookingDate(), today), c.amount().format(), c.accountName())).toList(),
                irregular, months);
    }

    static RejectionRow rejectionRow(finances.accounts.IncomeRejection rejection) {
        return new RejectionRow(rejection.id(), rejection.name(), rejection.amount().format());
    }

    static MonthView month(IncomeMonth income, YearMonth current, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale,
            java.util.Set<Long> pausedNow) {
        List<SourceRow> sources = income.sources().stream().map(row -> sourceRow(row, pausedNow.contains(row.source().id()), today)).toList();
        List<SourceOption> options = income.sources().stream().filter(s -> !s.source().builtIn())
                .map(s -> new SourceOption(s.source().id(), s.source().name())).toList();
        return new MonthView(income.month().toString(), income.month().minusMonths(1).toString(), income.month().plusMonths(1).toString(),
                current.toString(), sources, income.other().stream().map(r -> received(r, today)).toList(),
                income.categorised().stream().map(r -> received(r, today)).toList(), options,
                new Totals(income.expectedTotal().format(), income.receivedFromSources().format(), income.otherTotal().format(),
                        income.allIncome().format()),
                basis(income.basis(), zone, today, stale), !sources.isEmpty());
    }

    private static SourceRow sourceRow(IncomeMonth.SourceMonth month, boolean pausedNow, LocalDate today) {
        IncomeSource source = month.source();
        String payer = source.counterpartyName() != null ? source.counterpartyName() : source.counterpartyIban();
        long difference = month.difference().cents();
        return new SourceRow(source.id(), source.name(), source.isRepeating(), source.amount() == null ? null : source.amount().format(),
                source.rhythm() == null ? null : "rhythm." + source.rhythm().code(), payer,
                month.expected().map(m -> m.format()).orElse(null), month.expected().map(m -> AccountsController.plainAmount(m)).orElse(""),
                month.received().format(), Money.ofCents(Math.abs(difference)).format(), difference > 0 ? "above" : difference < 0 ? "below" : "even",
                month.rows().stream().map(r -> received(r, today)).toList(), source.builtIn(), month.percent().isPresent() ? month.percent().getAsInt() : null,
                month.paused(), pausedNow);
    }

    private static ReceivedRow received(IncomeMonth.Received received, LocalDate today) {
        return new ReceivedRow(received.transactionId(), DateText.shortDate(received.booked(), today), received.counterparty(), received.accountId(),
                received.accountName(), AmountText.signed(received.amount()), received.byHand(),
                received.linkMonths().stream().map(YearMonth::toString).toList());
    }

    static Basis basis(Optional<FixedCostBasis> basis, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        return basis.map(b -> {
            Freshness.Stale first = FreshnessService.firstStale(Optional.of(b), stale);
            return new Basis(b.oldestDelivery().map(at -> AccountViews.delivery(at, zone, today)).orElse(null), AccountViews.stale(first));
        }).orElse(null);
    }
}
