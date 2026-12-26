package finances.web;

import finances.money.BusinessFixedCostsSummary;
import finances.money.Freshness;
import finances.money.Money;
import finances.sync.BusinessFixedCost;
import finances.sync.BusinessFixedCostsFetchRow;
import finances.sync.BusinessFixedCostsReason;
import finances.sync.BusinessFixedCostsService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * What the pages show of the business-fixed-costs source (issue #175): texts are message keys (the templates hold none), the age is shown as
 * every figure's is. The figures come from {@link BusinessFixedCostsSummary}; this class only formats them and picks message keys. The
 * address of the source and its token are never shown, only whether they are there. Nothing here logs, and nothing here is subtracted from a
 * headline number.
 */
final class BusinessFixedCostsViews {

    static final int FETCHES_SHOWN = 10;

    private BusinessFixedCostsViews() {
    }

    /** One cost of the tool: what it is, what it costs per charge, how often and when the next charge is due. */
    record Row(String name, String amount, String rhythmKey, String nextDue, String counterparty, boolean overdue, String tileDay, String tileMonth) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }
    }

    /** The sub-section of the fixed costs page: its own totals, every cost, and how old the list is. */
    record Block(String perMonth, String perYear, List<Row> rows, PrivateExpensesViews.AgeView age, AccountViews.StaleView stale) {
    }

    /** The costs of the tool that are still to come this month, for the overview: their total, each one, and how old the list is. */
    record Coming(String total, List<Row> rows, PrivateExpensesViews.AgeView age, AccountViews.StaleView stale) {

        /** The rows Today lists: the first {@link FixedCostViews#TODAY_ROWS}. */
        public List<Row> visible() {
            return rows.size() <= FixedCostViews.TODAY_ROWS ? rows : rows.subList(0, FixedCostViews.TODAY_ROWS);
        }

        /** How many are past their date and not marked as paid. */
        public long overdueCount() {
            return rows.stream().filter(Row::overdue).count();
        }

        public int hiddenCount() {
            return Math.max(0, rows.size() - FixedCostViews.TODAY_ROWS);
        }
    }

    /**
     * The list of an earlier source that is set apart (issue #626): the message key (an empty list has its own wording), the count and the local
     * date of the answer it came from. The address, the host and the fingerprint are never in it.
     */
    record SourceChange(String messageKey, int count, String date) {
    }

    /** One fetch: how it was started and how it ended. {@code earlierSource} (issue #626): it was made from an address that is not the configured one any more. */
    record FetchRow(String when, String triggerKey, String outcome, String reasonKey, String field, boolean olderNote, int stored, boolean earlierSource) {
        public boolean ok() {
            return "ok".equals(outcome);
        }

        public boolean failed() {
            return "failed".equals(outcome);
        }

        public boolean hasField() {
            return field != null;
        }
    }

    /** The settings section. {@code last} is the newest fetch (null when none). */
    record Section(boolean configured, boolean https, boolean tokenPresent, boolean tokenOverPlainHttp, PrivateExpensesViews.AgeView age,
            AccountViews.StaleView stale, FetchRow last, List<FetchRow> fetches, String noticeKey, SourceChange sourceChange) {
        public boolean hasAge() {
            return age != null;
        }

        public boolean hasLast() {
            return last != null;
        }

        public boolean hasFetches() {
            return !fetches.isEmpty();
        }

        public boolean hasNotice() {
            return noticeKey != null;
        }

        public boolean hasSourceChange() {
            return sourceChange != null;
        }
    }

    /** Only the outcomes of the Test button become a message: whatever else is in the address is ignored. */
    static String notice(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "ok", "failed", "busy" -> "businessfixedcosts.notice." + code;
            case "kept" -> "businessfixedcosts.sourceChanged.done.kept";
            default -> null;
        };
    }

    static Section section(BusinessFixedCostsService service, Clock clock, String noticeKey) {
        if (!service.configured()) {
            return new Section(false, false, false, false, null, null, null, List.of(), noticeKey, null);
        }
        ZoneId zone = clock.getZone();
        List<FetchRow> fetches = service.recentFetches(FETCHES_SHOWN).stream().map(row -> fetch(row, zone)).toList();
        Optional<Instant> asOf = service.appliedAsOf();
        return new Section(true, service.https(), service.tokenPresent(), service.tokenOverPlainHttp(),
                asOf.map(moment -> PrivateExpensesViews.age(moment, LocalDate.now(clock), zone)).orElse(null), stale(service),
                fetches.isEmpty() ? null : fetches.getFirst(), fetches, noticeKey, sourceChange(service, zone));
    }

    /** The notice about a set-apart list, or null when there is none (always null with no source configured). Local date in {@code zone}. */
    static SourceChange sourceChange(BusinessFixedCostsService service, ZoneId zone) {
        return service.sourceChange().map(change -> new SourceChange(
                change.count() == 0 ? "businessfixedcosts.sourceChanged.empty" : "businessfixedcosts.sourceChanged", change.count(),
                DateText.longDate(change.asOf().atZone(zone).toLocalDate()))).orElse(null);
    }

    /** The summary of what is stored; null unless a source is configured and holds at least one cost (nothing about it shows otherwise). */
    private static BusinessFixedCostsSummary.Summary summary(BusinessFixedCostsService service, LocalDate today) {
        if (!service.configured()) {
            return null;
        }
        List<BusinessFixedCost> stored = service.costs();
        if (stored.isEmpty() || service.appliedAsOf().isEmpty()) {
            return null;
        }
        return BusinessFixedCostsSummary.of(stored.stream().map(cost -> new BusinessFixedCostsSummary.Cost(cost.id(), cost.name(),
                Money.ofCents(cost.amountCents()), cost.rhythm(), cost.nextDue(), cost.counterparty())).toList(), today);
    }

    /** The sub-section of the fixed costs page; null when there is nothing to show. */
    static Block block(BusinessFixedCostsService service, Clock clock) {
        LocalDate today = LocalDate.now(clock);
        BusinessFixedCostsSummary.Summary summary = summary(service, today);
        if (summary == null) {
            return null;
        }
        Instant asOf = service.appliedAsOf().orElseThrow();
        return new Block(summary.perMonth().format(), summary.perYear().format(), summary.entries().stream().map(e -> row(e, today)).toList(),
                PrivateExpensesViews.age(asOf, today, clock.getZone()), stale(service));
    }

    /** The line of the overview's "still to come" card; null when no cost of the tool is still to come. */
    static Coming coming(BusinessFixedCostsService service, Clock clock) {
        LocalDate today = LocalDate.now(clock);
        BusinessFixedCostsSummary.Summary summary = summary(service, today);
        if (summary == null || !summary.hasStillToCome()) {
            return null;
        }
        Instant asOf = service.appliedAsOf().orElseThrow();
        return new Coming(summary.stillToComeTotal().format(), summary.stillToCome().stream().map(e -> row(e, today)).toList(),
                PrivateExpensesViews.age(asOf, today, clock.getZone()), stale(service));
    }

    private static Row row(BusinessFixedCostsSummary.Entry entry, LocalDate today) {
        BusinessFixedCostsSummary.Cost cost = entry.cost();
        return new Row(cost.name(), cost.amount().format(), "rhythm." + cost.rhythm().code(), DateText.shortDate(cost.nextDue(), today), cost.counterparty(),
                entry.overdue(), DateText.tileDay(cost.nextDue()), DateText.tileMonth(cost.nextDue()));
    }

    /** Why what is stored is stale, as message keys; a failed fetch names its reason only when the code is one this application knows. */
    static AccountViews.StaleView stale(BusinessFixedCostsService service) {
        Freshness.Stale stale = service.standing().orElse(null);
        if (stale == null) {
            return null;
        }
        if (stale.reason() == Freshness.Reason.SOURCE_FAILED) {
            BusinessFixedCostsReason known = BusinessFixedCostsReason.ofCode(stale.detail());
            return known == null ? new AccountViews.StaleView("stale.reason.unknown", null, null)
                    : new AccountViews.StaleView("stale.reason.source_failed", null, "businessfixedcosts.reason." + known.code());
        }
        return AccountViews.stale(stale);
    }

    private static FetchRow fetch(BusinessFixedCostsFetchRow row, ZoneId zone) {
        String reasonKey = row.ok() ? (row.olderNote() ? "businessfixedcosts.reason.older_than_known" : null)
                : "businessfixedcosts.reason." + reasonCode(row.reason());
        return new FetchRow(BankViews.moment(row.startedAt(), zone), "businessfixedcosts.trigger." + triggerCode(row.trigger()), row.outcome(), reasonKey,
                row.reasonField(), row.olderNote(), row.stored(), row.earlierSource());
    }

    private static String triggerCode(String trigger) {
        return switch (String.valueOf(trigger)) {
            case "scheduled", "user" -> trigger;
            default -> "test";
        };
    }

    /** Only a code this application names becomes a message key. */
    private static String reasonCode(String reason) {
        BusinessFixedCostsReason known = BusinessFixedCostsReason.ofCode(reason);
        return known == null ? "unexpected" : known.code();
    }
}
