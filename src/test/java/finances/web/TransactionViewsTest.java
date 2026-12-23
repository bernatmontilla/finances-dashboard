package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionSort;
import finances.accounts.TransactionStatus;
import finances.accounts.TransactionTotals;
import finances.accounts.TransferCandidate;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which way money moves is decided here, never in a template (issue #78). */
class TransactionViewsTest {

    @Test
    void moneyComingInIsIncoming() {
        assertThat(TransactionViews.isIncoming(Money.eur(1234))).isTrue();
    }

    @Test
    void moneyGoingOutIsNot() {
        assertThat(TransactionViews.isIncoming(Money.eur(-1234))).isFalse();
    }

    @Test
    void zeroIsNeither() {
        assertThat(TransactionViews.isIncoming(Money.eur(0))).isFalse();
    }

    // ----- the filters of the address (issue #84)

    private static TransactionViews.FilterForm form(String q, String account, String scope, String from, String to, String direction,
            String min, String max) {
        return new TransactionViews.FilterForm(q, account, scope, from, to, direction, min, max);
    }

    @Test
    void anEmptyFormIsNoFilterAndEverythingReadableBecomesAPartOfTheFilter() {
        assertThat(TransactionViews.parse(TransactionViews.FilterForm.EMPTY).filter().isEmpty()).isTrue();

        TransactionViews.Parsed parsed = TransactionViews.parse(form(" corner ", "7", "business", "2026-10-01", "2026-10-31", "out", "10", "1.234,50"));

        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.filter()).isEqualTo(new TransactionFilter("corner", 7L, Scope.BUSINESS, LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), TransactionFilter.Direction.OUT, 1000L, 123450L));
    }

    @Test
    void whatCannotBeReadNamesItsFieldAndIsNeverGuessed() {
        assertThat(TransactionViews.parse(form("", "", "", "2026-13-01", "", "", "", "")).errors()).containsExactly("transactions.filter.error.from");
        assertThat(TransactionViews.parse(form("", "", "", "", "tomorrow", "", "", "")).errors()).containsExactly("transactions.filter.error.to");
        assertThat(TransactionViews.parse(form("", "", "", "2026-10-31", "2026-10-01", "", "", "")).errors()).containsExactly("transactions.filter.error.dates");
        assertThat(TransactionViews.parse(form("", "", "", "", "", "", "abc", "")).errors()).containsExactly("transactions.filter.error.min");
        assertThat(TransactionViews.parse(form("", "", "", "", "", "", "", "-5")).errors()).containsExactly("transactions.filter.error.max");
        assertThat(TransactionViews.parse(form("", "", "", "", "", "", "50", "10")).errors()).containsExactly("transactions.filter.error.amounts");
        assertThat(TransactionViews.parse(form("", "", "other", "", "", "", "", "")).errors()).containsExactly("transactions.filter.error.scope");
        assertThat(TransactionViews.parse(form("", "", "", "", "", "sideways", "", "")).errors()).containsExactly("transactions.filter.error.direction");
        assertThat(TransactionViews.parse(form("", "x", "", "", "", "", "", "")).errors()).containsExactly("transactions.filter.error.account");
        assertThat(TransactionViews.parse(form("", "", "", "", "", "", "1,5", "")).valid()).isTrue();
    }

    @Test
    void severalAccountsAreSeveralIdsInOneParameterAndOneAccountStaysTheSingleAccountOfTheFilter() {
        TransactionFilter two = TransactionViews.parse(form("", "7,9", "", "", "", "", "", "")).filter();
        assertThat(two.accountId()).isNull();
        assertThat(two.accountIds()).containsExactly(7L, 9L);
        TransactionFilter one = TransactionViews.parse(form("", "7", "", "", "", "", "", "")).filter();
        assertThat(one.accountId()).isEqualTo(7L);
        assertThat(one.accountIds()).isEmpty();
        assertThat(TransactionViews.parse(form("", "7,7", "", "", "", "", "", "")).filter().accountId()).isEqualTo(7L);
        assertThat(TransactionViews.parse(form("", "7,x", "", "", "", "", "", "")).errors()).containsExactly("transactions.filter.error.account");
        assertThat(TransactionViews.href("/transactions", form("", "7,9", "", "", "", "", "", ""), 0)).isEqualTo("/transactions?account=7,9");
        assertThat(TransactionViews.accountOptions(List.of(), "7,9")).isEmpty();
    }

    @Test
    void theAddressKeepsEveryFilterAndOnlyTheFiltersThatAreSet() {
        TransactionViews.FilterForm both = form("corner & co", "", "private", "2026-10-01", "", "", "", "");

        assertThat(TransactionViews.href("/transactions", both, 0)).isEqualTo("/transactions?q=corner%20%26%20co&scope=private&from=2026-10-01");
        assertThat(TransactionViews.href("/transactions", both, 2)).isEqualTo("/transactions?q=corner%20%26%20co&scope=private&from=2026-10-01&page=2");
        assertThat(TransactionViews.href("/accounts/5", TransactionViews.FilterForm.EMPTY, 1)).isEqualTo("/accounts/5?page=1");
        assertThat(TransactionViews.href("/transactions", TransactionViews.FilterForm.EMPTY, 0)).isEqualTo("/transactions");
    }

    @Test
    void theAddressKeepsTheOrderAfterTheFiltersAndBeforeThePageAndLeavesItOutForTheDefault() {
        TransactionViews.FilterForm form = form("", "", "private", "", "", "", "", "");
        TransactionSort amountAsc = new TransactionSort(TransactionSort.Column.AMOUNT, TransactionSort.Order.ASC);

        assertThat(TransactionViews.href("/transactions", form, TransactionSort.DEFAULT, 2)).isEqualTo("/transactions?scope=private&page=2");
        assertThat(TransactionViews.href("/transactions", form, amountAsc, 2)).isEqualTo("/transactions?scope=private&sort=amount&order=asc&page=2");
        assertThat(TransactionViews.href("/transactions", form, amountAsc, 0)).isEqualTo("/transactions?scope=private&sort=amount&order=asc");
    }

    @Test
    void theModeOfChoosingRowsComesAfterTheOrderAndBeforeThePageAndOnlyWhenAsked() {
        TransactionViews.FilterForm form = form("", "", "private", "", "", "", "", "");
        TransactionSort amountAsc = new TransactionSort(TransactionSort.Column.AMOUNT, TransactionSort.Order.ASC);

        assertThat(TransactionViews.href("/transactions", form, amountAsc, 2, true)).isEqualTo("/transactions?scope=private&sort=amount&order=asc&select=1&page=2");
        assertThat(TransactionViews.href("/transactions", form, TransactionSort.DEFAULT, 0, true)).isEqualTo("/transactions?scope=private&select=1");
        assertThat(TransactionViews.href("/transactions", form, amountAsc, 2, false)).isEqualTo(TransactionViews.href("/transactions", form, amountAsc, 2));
        assertThat(TransactionViews.sortView("/transactions", form, TransactionSort.DEFAULT, true).amount().href())
                .isEqualTo("/transactions?scope=private&sort=amount&order=desc&select=1");
        assertThat(TransactionViews.quickChoices(form, TransactionSort.DEFAULT, LocalDate.of(2026, 11, 20), true))
                .allSatisfy(c -> assertThat(c.href()).contains("select=1"));
    }

    @Test
    void theSortHeadersFlipTheCurrentColumnMarkItAndKeepTheFiltersButNotThePage() {
        TransactionViews.FilterForm form = form("", "", "private", "", "", "", "", "");
        TransactionViews.SortView view = TransactionViews.sortView("/transactions", form,
                new TransactionSort(TransactionSort.Column.AMOUNT, TransactionSort.Order.DESC));

        assertThat(view.amount().ariaSort()).isEqualTo("descending");
        assertThat(view.amount().orderKey()).isEqualTo("transactions.sort.amount.desc");
        assertThat(view.amount().href()).isEqualTo("/transactions?scope=private&sort=amount&order=asc");
        assertThat(view.date().ariaSort()).isEqualTo("none");
        assertThat(view.date().orderKey()).isNull();
        assertThat(view.date().href()).isEqualTo("/transactions?scope=private");
        assertThat(view.counterparty().ariaSort()).isEqualTo("none");
        assertThat(view.counterparty().href()).isEqualTo("/transactions?scope=private&sort=counterparty&order=asc");
        assertThat(view.description().href()).isEqualTo("/transactions?scope=private&sort=description&order=asc");
        assertThat(view.category().href()).isEqualTo("/transactions?scope=private&sort=category&order=asc");
        assertThat(view.account().href()).isEqualTo("/transactions?scope=private&sort=account&order=asc");
        assertThat(TransactionViews.sortView("/transactions", form, new TransactionSort(TransactionSort.Column.CATEGORY, TransactionSort.Order.ASC)).category().orderKey())
                .isEqualTo("transactions.sort.category.asc");
        TransactionViews.SortView standard = TransactionViews.sortView("/transactions", TransactionViews.FilterForm.EMPTY, TransactionSort.DEFAULT);
        assertThat(standard.date().ariaSort()).isEqualTo("descending");
        assertThat(standard.date().href()).isEqualTo("/transactions?sort=date&order=asc");
    }

    @Test
    void theQuickChoicesKeepTheOrder() {
        List<TransactionViews.Quick> choices = TransactionViews.quickChoices(TransactionViews.FilterForm.EMPTY,
                new TransactionSort(TransactionSort.Column.AMOUNT, TransactionSort.Order.ASC), LocalDate.of(2026, 11, 20));

        assertThat(choices).allSatisfy(c -> assertThat(c.href()).contains("sort=amount&order=asc").doesNotContain("page="));
    }

    @Test
    void theCategoryFilterTakesAnIdOrNoneAndRefusesAnythingElseWithoutGuessing() {
        TransactionViews.FilterForm byId = new TransactionViews.FilterForm("", "", "", "", "", "", "", "", "12");
        TransactionViews.FilterForm none = new TransactionViews.FilterForm("", "", "", "", "", "", "", "", "none");

        assertThat(TransactionViews.parse(byId).filter().categoryId()).isEqualTo(12L);
        assertThat(TransactionViews.parse(none).filter().categoryId()).isEqualTo(TransactionFilter.NO_CATEGORY);
        assertThat(TransactionViews.parse(new TransactionViews.FilterForm("", "", "", "", "", "", "", "", "abc")).errors())
                .containsExactly("transactions.filter.error.category");
        assertThat(TransactionViews.parse(new TransactionViews.FilterForm("", "", "", "", "", "", "", "", "-5")).errors())
                .containsExactly("transactions.filter.error.category");
        assertThat(TransactionViews.href("/transactions", byId, 0)).isEqualTo("/transactions?category=12");
        assertThat(TransactionViews.href("/transactions", none, 1)).isEqualTo("/transactions?category=none&page=1");
    }

    @Test
    void theSummaryNamesTheCategoryOfTheFilter() {
        TransactionFilter byCategory = new TransactionFilter(null, null, null, null, null, null, null, null, 12L);
        TransactionFilter none = new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.NO_CATEGORY);

        assertThat(TransactionViews.summary(byCategory, null, "Groceries")).containsExactly(new TransactionViews.Chip("transactions.filter.summary.category", "Groceries"));
        assertThat(TransactionViews.summary(none, null, null)).containsExactly(new TransactionViews.Chip("transactions.filter.summary.noCategory", ""));
    }

    @Test
    void theQuickChoicesAreWholePeriodsFromTheClockAndKeepTheOtherFilters() {
        List<TransactionViews.Quick> choices = TransactionViews.quickChoices(form("corner", "", "", "2020-01-01", "", "out", "", ""),
                LocalDate.of(2026, 11, 15));

        assertThat(choices).extracting(TransactionViews.Quick::key).containsExactly("transactions.filter.thisMonth",
                "transactions.filter.lastMonth", "transactions.filter.thisYear");
        assertThat(choices).extracting(TransactionViews.Quick::href).containsExactly(
                "/transactions?q=corner&from=2026-11-01&to=2026-11-30&direction=out",
                "/transactions?q=corner&from=2026-10-01&to=2026-10-31&direction=out",
                "/transactions?q=corner&from=2026-01-01&to=2026-12-31&direction=out");
        assertThat(TransactionViews.quickChoices(TransactionViews.FilterForm.EMPTY, LocalDate.of(2027, 1, 20)).get(1).href())
                .isEqualTo("/transactions?from=2026-12-01&to=2026-12-31");
    }

    @Test
    void theSummaryNamesEveryFilterTheTotalsCover() {
        assertThat(TransactionViews.summary(TransactionFilter.none(), null)).isEmpty();

        List<TransactionViews.Chip> chips = TransactionViews.summary(new TransactionFilter("corner", 3L, Scope.PRIVATE, LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), TransactionFilter.Direction.IN, 1000L, 123456L), "Everyday");

        assertThat(chips).extracting(TransactionViews.Chip::key).containsExactly("transactions.filter.summary.q",
                "transactions.filter.summary.account", "transactions.filter.summary.scope.private", "transactions.filter.summary.from",
                "transactions.filter.summary.to", "transactions.filter.summary.in", "transactions.filter.summary.min", "transactions.filter.summary.max");
        assertThat(chips).extracting(TransactionViews.Chip::value).containsExactly("corner", "Everyday", "", "1 October 2026", "31 October 2026", "", "€10.00",
                "€1,234.56");
    }

    @Test
    void totalsAreShownInCentsFormattedAndPickSingularOrPlural() {
        TransactionViews.TotalsView view = TransactionViews.totals(new TransactionTotals(4, 1, Money.eur(10000), Money.eur(-124690)));

        assertThat(view.countKey()).isEqualTo("transactions.totals.many");
        assertThat(view.incoming()).isEqualTo("€100.00");
        assertThat(view.outgoing()).isEqualTo("-€1,246.90");
        assertThat(view.hasPending()).isTrue();
        assertThat(TransactionViews.totals(new TransactionTotals(1, 0, Money.eur(0), Money.eur(-100))).countKey()).isEqualTo("transactions.totals.one");
    }

    @Test
    void transfersAreCountedSeparatelyWithTheirOwnSingularAndPlural() {
        TransactionViews.TotalsView one = TransactionViews.totals(new TransactionTotals(3, 0, Money.eur(0), Money.eur(-5000), 1));
        TransactionViews.TotalsView two = TransactionViews.totals(new TransactionTotals(3, 0, Money.eur(0), Money.eur(-5000), 2));

        assertThat(one.hasTransfers()).isTrue();
        assertThat(one.transfersKey()).isEqualTo("transactions.totals.transfer");
        assertThat(two.transfersKey()).isEqualTo("transactions.totals.transfers");
        assertThat(TransactionViews.totals(new TransactionTotals(1, 0, Money.eur(0), Money.eur(-100))).hasTransfers()).isFalse();
        assertThat(TransactionViews.totals(new TransactionTotals(2, 0, Money.eur(0), Money.eur(0), 2)).isOnlyTransfers()).isTrue();
        assertThat(one.isOnlyTransfers()).isFalse();
    }

    @Test
    void aTransferIsLabelledByDirectionAndTheOwnersNotATransferIsOnlyOnTheDetailPage() {
        var paired = new finances.accounts.Transfer(1, finances.accounts.Transfer.Kind.PAIRED, 2L, "Savings", null, true);
        var not = new finances.accounts.Transfer(3, finances.accounts.Transfer.Kind.NOT_TRANSFER, null, null, null, false);

        assertThat(TransactionViews.transferView(paired, false, true).key()).isEqualTo("transfer.to");
        assertThat(TransactionViews.transferView(paired, true, true).key()).isEqualTo("transfer.from");
        assertThat(TransactionViews.transferView(paired, true, true).crossesScope()).isTrue();
        assertThat(TransactionViews.transferView(not, false, true)).isNull();
        assertThat(TransactionViews.transferView(not, false, false).notTransfer()).isTrue();
        assertThat(TransactionViews.transferView(null, false, true)).isNull();
        assertThat(TransactionViews.parse(new TransactionViews.FilterForm("", "", "", "", "", "", "", "", "transfers")).filter().categoryId())
                .isEqualTo(finances.accounts.TransactionFilter.TRANSFERS);
    }

    @Test
    void aPairMadeByHandIsLabelledByDirectionAndShowsThatItIsByHand() {
        var out = TransactionViews.transferView(new finances.accounts.Transfer(1, finances.accounts.Transfer.Kind.HAND_PAIRED, 2L, "Savings", null, true), false, true);
        var in = TransactionViews.transferView(new finances.accounts.Transfer(2, finances.accounts.Transfer.Kind.HAND_PAIRED, 1L, "Everyday", null, false), true, true);

        assertThat(out.key()).isEqualTo("transfer.to");
        assertThat(in.key()).isEqualTo("transfer.from");
        assertThat(out.byHand()).isTrue();
        assertThat(out.crossesScope()).isTrue();
        assertThat(out.otherId()).isEqualTo(2L);
        assertThat(out.account()).isEqualTo("Savings");
        assertThat(out.notTransfer()).isFalse();
    }

    // ----- the list a transaction was opened from (issue #137)

    @Test
    void aRowRemembersTheFiltersTheOrderAndThePageOfItsListAndAPlainListRemembersNothing() {
        TransactionViews.FilterForm filtered = form("corner & co", "7,9", "private", "2026-10-01", "", "", "", "");

        assertThat(TransactionViews.backQuery(TransactionViews.FilterForm.EMPTY, TransactionSort.DEFAULT, 0)).isNull();
        assertThat(TransactionViews.backQuery(filtered, TransactionSort.parse("amount", "asc"), 2))
                .isEqualTo("q=corner%20%26%20co&account=7,9&scope=private&from=2026-10-01&sort=amount&order=asc&page=2");
        assertThat(TransactionViews.backQuery(TransactionViews.FilterForm.EMPTY, TransactionSort.DEFAULT, 3)).isEqualTo("page=3");
    }

    @Test
    void aBackValueIsReadLikeTheQueryOfTheListAndNothingElseSurvives() {
        TransactionViews.FilterForm filtered = form("corner & co", "7,9", "private", "2026-10-01", "", "", "", "");
        TransactionSort sort = TransactionSort.parse("amount", "asc");
        String back = TransactionViews.backQuery(filtered, sort, 2);

        TransactionViews.ListContext context = TransactionViews.listContext(back);

        assertThat(context.form()).isEqualTo(filtered);
        assertThat(context.sort()).isEqualTo(sort);
        assertThat(context.page()).isEqualTo(2);
        assertThat(context.href("/transactions")).isEqualTo("/transactions?" + back);
        // Anything else, or nothing, leads to the plain list, never to another address.
        assertThat(TransactionViews.listContext("next=https://example.com/x&q=a").href("/transactions")).isEqualTo("/transactions?q=a");
        assertThat(TransactionViews.listContext(null).href("/transactions")).isEqualTo("/transactions");
        assertThat(TransactionViews.listContext("page=abc&sort=bogus").href("/transactions")).isEqualTo("/transactions");
        assertThat(TransactionViews.listContext("q=%zz").href("/transactions")).as("a broken escape").isEqualTo("/transactions");
    }

    // ----- the filter card (issue #726)

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);

    private static TransactionViews.FilterForm dates(String from, String to) {
        return new TransactionViews.FilterForm("", "", "", from, to, "", "", "");
    }

    @Test
    void theCardListsTwentyFourMonthsNewestFirstAndSelectsAnyTimeWithoutDates() {
        TransactionViews.Card card = TransactionViews.card(TransactionViews.FilterForm.EMPTY, TODAY);

        assertThat(card.months()).hasSize(25);
        assertThat(card.months().get(0)).isEqualTo(new TransactionViews.MonthOption("any", null, true));
        assertThat(card.months().get(1)).isEqualTo(new TransactionViews.MonthOption("2026-11", "November 2026", false));
        assertThat(card.months().get(24).value()).isEqualTo("2024-12");
        assertThat(card.customDates()).isFalse();
        // The option the filter has posts nothing, the others post their month: a typed date is never undone by a select showing the old month.
        assertThat(card.months().get(0).posted()).isEmpty();
        assertThat(card.months().get(1).posted()).isEqualTo("2026-11");
        TransactionViews.Card chosen = TransactionViews.card(dates("2026-10-01", "2026-10-31"), TODAY);
        assertThat(chosen.months().get(0).posted()).isEqualTo("any");
        assertThat(chosen.months().get(2).posted()).isEmpty();
    }

    @Test
    void aWholeListedMonthIsSelected() {
        TransactionViews.Card card = TransactionViews.card(dates("2026-10-01", "2026-10-31"), TODAY);

        assertThat(card.months()).filteredOn(TransactionViews.MonthOption::selected).extracting(TransactionViews.MonthOption::value).containsExactly("2026-10");
        assertThat(card.customDates()).isFalse();
    }

    @Test
    void otherDatesSelectNoMonth() {
        for (TransactionViews.FilterForm form : List.of(dates("2026-11-03", "2026-11-20"), dates("2026-11-01", ""), dates("", "2026-11-30"),
                dates("2020-01-01", "2020-01-31"), dates("2026-12-01", "2026-12-31"))) {
            TransactionViews.Card card = TransactionViews.card(form, TODAY);
            assertThat(card.customDates()).as(form.toString()).isTrue();
            assertThat(card.months()).as(form.toString()).noneMatch(TransactionViews.MonthOption::selected);
        }
    }

    @Test
    void oneAccountStaysInTheSelectAndSeveralAreSaid() {
        assertThat(TransactionViews.card(new TransactionViews.FilterForm("", "1", "", "", "", "", "", ""), TODAY).severalAccounts()).isFalse();
        TransactionViews.Card several = TransactionViews.card(new TransactionViews.FilterForm("", "1,2", "", "", "", "", "", ""), TODAY);
        assertThat(several.severalAccounts()).isTrue();
    }

    private static List<String> without(TransactionViews.FilterForm form, TransactionSort sort, boolean choosing) {
        List<TransactionViews.Chip> summary = TransactionViews.summary(TransactionViews.parse(form).filter(), "Everyday", "Groceries", "Pay");
        return TransactionViews.applied(summary, form, sort, choosing).stream().map(TransactionViews.Applied::withoutHref).toList();
    }

    @Test
    void everyFilterInUseCanBeTakenOffAloneAndTheOthersStay() {
        // Each form has the search and one more part: taking that part off leaves the search, whatever the part is.
        for (TransactionViews.FilterForm form : List.of(new TransactionViews.FilterForm("corner", "1,2", "", "", "", "", "", ""),
                new TransactionViews.FilterForm("corner", "", "private", "", "", "", "", ""), new TransactionViews.FilterForm("corner", "", "", "2026-11-03", "", "", "", ""),
                new TransactionViews.FilterForm("corner", "", "", "", "2026-11-20", "", "", ""), new TransactionViews.FilterForm("corner", "", "", "", "", "in", "", ""),
                new TransactionViews.FilterForm("corner", "", "", "", "", "out", "", ""), new TransactionViews.FilterForm("corner", "", "", "", "", "", "5", ""),
                new TransactionViews.FilterForm("corner", "", "", "", "", "", "", "50"), new TransactionViews.FilterForm("corner", "", "", "", "", "", "", "", "12"),
                new TransactionViews.FilterForm("corner", "", "", "", "", "", "", "", "none"), new TransactionViews.FilterForm("corner", "", "", "", "", "", "", "", "transfers"),
                new TransactionViews.FilterForm("corner", "", "", "", "", "", "", "", "", "", "hint"))) {
            assertThat(without(form, TransactionSort.DEFAULT, false)).as(form.toString()).hasSize(2).contains("/transactions?q=corner");
        }
        assertThat(without(TransactionViews.FilterForm.EMPTY, TransactionSort.DEFAULT, false)).isEmpty();
    }

    @Test
    void aWholeMonthIsOneFilterAndTheOrderAndTheModeStay() {
        TransactionViews.FilterForm form = new TransactionViews.FilterForm("", "", "private", "2026-11-01", "2026-11-30", "", "", "", "12");
        List<TransactionViews.Chip> summary = TransactionViews.summary(TransactionViews.parse(form).filter(), null, "Groceries");

        assertThat(TransactionViews.applied(summary, form, TransactionSort.parse("amount", "asc"), true)).containsExactly(
                new TransactionViews.Applied(new TransactionViews.Chip("transactions.filter.summary.scope.private", ""),
                        "/transactions?from=2026-11-01&to=2026-11-30&category=12&sort=amount&order=asc&select=1"),
                new TransactionViews.Applied(new TransactionViews.Chip("transactions.filter.summary.month", "November 2026"),
                        "/transactions?scope=private&category=12&sort=amount&order=asc&select=1"),
                new TransactionViews.Applied(new TransactionViews.Chip("transactions.filter.summary.category", "Groceries"),
                        "/transactions?scope=private&from=2026-11-01&to=2026-11-30&sort=amount&order=asc&select=1"));
    }

    @Test
    void aMonthIsReadAsItsFirstAndLastDayAndAnythingElseIsRefused() {
        assertThat(TransactionViews.monthRange("2026-02")).containsExactly(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28));
        assertThat(TransactionViews.monthRange("2028-02")).containsExactly(LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29));
        for (String text : List.of("2026-13", "2026-00", "2026-1", "26-11", "2026-11-01", "abc", "any", "2026/11")) {
            assertThat(TransactionViews.monthRange(text)).as(text).isNull();
        }
    }

    @Test
    void severalAccountsAreOneListWithoutEmptyParts() {
        // The account select posts an empty value next to the ticked boxes.
        assertThat(new TransactionViews.FilterForm("", ",1,2", "", "", "", "", "", "").account()).isEqualTo("1,2");
        assertThat(new TransactionViews.FilterForm("", " 1 , , 2,", "", "", "", "", "", "").account()).isEqualTo("1,2");
        assertThat(new TransactionViews.FilterForm("", ",", "", "", "", "", "", "").account()).isEmpty();
        // The select and a box of the same account post it twice: still one account.
        assertThat(new TransactionViews.FilterForm("", "3,3", "", "", "", "", "", "").account()).isEqualTo("3");
    }

    private static finances.accounts.Account account(long id, Scope scope, boolean archived) {
        return new finances.accounts.Account(id, "Account " + id, scope, finances.accounts.Kind.CURRENT, finances.accounts.Source.MANUAL, "", archived);
    }

    @Test
    void theAgeOfAListIsTheOldestDeliveryOfTheAccountsItCovers() {
        List<finances.accounts.Account> active = List.of(account(1, Scope.PRIVATE, false), account(2, Scope.PRIVATE, false), account(3, Scope.BUSINESS, false));
        List<finances.accounts.Account> every = new java.util.ArrayList<>(active);
        every.add(account(4, Scope.PRIVATE, true));
        Instant day1 = Instant.parse("2026-11-19T07:00:00Z");
        Instant day2 = Instant.parse("2026-11-10T07:00:00Z");
        Instant day3 = Instant.parse("2026-11-01T07:00:00Z");
        Instant day4 = Instant.parse("2026-10-01T07:00:00Z");
        java.util.Map<Long, Instant> delivered = java.util.Map.of(1L, day1, 2L, day2, 3L, day3, 4L, day4);

        TransactionFilter all = TransactionViews.parse(TransactionViews.FilterForm.EMPTY).filter();
        assertThat(TransactionViews.oldestDelivery(all, active, every, delivered)).contains(day3);
        TransactionFilter privateOnly = TransactionViews.parse(new TransactionViews.FilterForm("", "", "private", "", "", "", "", "")).filter();
        assertThat(TransactionViews.oldestDelivery(privateOnly, active, every, delivered)).contains(day2);
        TransactionFilter one = TransactionViews.parse(new TransactionViews.FilterForm("", "1", "", "", "", "", "", "")).filter();
        assertThat(TransactionViews.oldestDelivery(one, active, every, delivered)).contains(day1);
        TransactionFilter several = TransactionViews.parse(new TransactionViews.FilterForm("", "1,2", "private", "", "", "", "", "")).filter();
        assertThat(TransactionViews.oldestDelivery(several, active, every, delivered)).contains(day2);
        // An archived account named by the filter counts: its rows are in the list.
        TransactionFilter archived = TransactionViews.parse(new TransactionViews.FilterForm("", "4", "", "", "", "", "", "")).filter();
        assertThat(TransactionViews.oldestDelivery(archived, active, every, delivered)).contains(day4);
        // An account that never delivered is left out; none delivered at all gives nothing.
        assertThat(TransactionViews.oldestDelivery(all, active, every, java.util.Map.of(1L, day1))).contains(day1);
        assertThat(TransactionViews.oldestDelivery(all, active, every, java.util.Map.of())).isEmpty();
    }

    @Test
    void aListIsOutOfDateWhenAnActiveAccountItCoversIs() {
        List<finances.accounts.Account> active = List.of(account(1, Scope.PRIVATE, false), account(2, Scope.PRIVATE, false), account(3, Scope.BUSINESS, false));
        finances.money.Freshness.Stale expired = new finances.money.Freshness.Stale(finances.money.Freshness.Reason.CONSENT_EXPIRED, java.time.Duration.ofDays(3), null);
        finances.money.Freshness.Stale old = new finances.money.Freshness.Stale(finances.money.Freshness.Reason.NOT_UPDATED, java.time.Duration.ofDays(20), null);
        java.util.Map<Long, finances.money.Freshness.Stale> stale = java.util.Map.of(2L, expired, 3L, old);

        TransactionFilter all = TransactionViews.parse(TransactionViews.FilterForm.EMPTY).filter();
        // Several are stale: the lowest account id gives the reason.
        assertThat(TransactionViews.listStale(all, active, stale)).isEqualTo(expired);
        // A filter naming only a fresh account: no mark.
        TransactionFilter fresh = TransactionViews.parse(new TransactionViews.FilterForm("", "1", "", "", "", "", "", "")).filter();
        assertThat(TransactionViews.listStale(fresh, active, stale)).isNull();
        // A scope: the stale account of that scope, not the one of the other.
        TransactionFilter business = TransactionViews.parse(new TransactionViews.FilterForm("", "", "business", "", "", "", "", "")).filter();
        assertThat(TransactionViews.listStale(business, active, stale)).isEqualTo(old);
        TransactionFilter freshScope = TransactionViews.parse(new TransactionViews.FilterForm("", "1", "private", "", "", "", "", "")).filter();
        assertThat(TransactionViews.listStale(freshScope, active, java.util.Map.of(3L, old))).isNull();
        // An archived account the filter names has no standing and no mark.
        TransactionFilter archived = TransactionViews.parse(new TransactionViews.FilterForm("", "4", "", "", "", "", "", "")).filter();
        assertThat(TransactionViews.listStale(archived, active, java.util.Map.of(4L, expired))).isNull();
    }

    // ----- the sign of an amount (issue #823)

    private static Transaction transaction(long cents) {
        return new Transaction(1L, 1L, "Example Current", LocalDate.of(2026, 12, 14), null, Money.eur(cents), "Corner Grocery", "NL10SHOP0000000101",
                "Weekly shop", TransactionStatus.BOOKED, Source.MANUAL, null, Instant.parse("2026-12-14T10:00:00Z"), Instant.parse("2026-12-14T10:00:00Z"),
                false, null, null, null, null);
    }

    @Test
    void aListedRowShowsItsAmountWithTheSignInOneText() {
        TransactionViews.Row out = TransactionViews.row(transaction(-1_234_56), null, null, null, false, LocalDate.of(2026, 12, 15));
        TransactionViews.Row in = TransactionViews.row(transaction(100_00), null, null, null, false, LocalDate.of(2026, 12, 15));

        assertThat(out.amount()).isEqualTo("− €1,234.56");
        assertThat(out.incoming()).isFalse();
        assertThat(in.amount()).isEqualTo("+ €100.00");
        assertThat(in.incoming()).isTrue();
    }

    @Test
    void theTransferCandidatesShowTheirAmountSigned() {
        List<TransactionViews.CandidateView> shown = TransactionViews.candidates(
                List.of(new TransferCandidate(2L, "Example Savings", LocalDate.of(2026, 12, 14), Money.eur(12_34))), LocalDate.of(2026, 12, 15));

        assertThat(shown).extracting(TransactionViews.CandidateView::amount).containsExactly("+ €12.34");
    }

    @Test
    void theDetailShowsItsAmountSigned() {
        assertThat(TransactionViews.detail(transaction(100_00), "{}", List.of(), null, java.time.ZoneId.of("UTC")).amount()).isEqualTo("+ €100.00");
        assertThat(TransactionViews.detail(transaction(-43_21), "{}", List.of(), null, java.time.ZoneId.of("UTC")).amount()).isEqualTo("− €43.21");
    }
}
