# 736: every shown date reads through DateText

Issue #736 (left out of #722). Part of M11. Only what a page shows changes: no figure, route, form field, stored value or
export changes.

## What

- `DateText` is the one formatter of a shown date or time. It gained `time(Instant, ZoneId)` (`07:10`, moved from
  `BankViews`). `BankViews.moment` and `BankViews.time` stay as thin callers of it, so the five views that call them
  (`AccountViews`, `AfterTaxViews`, `PrivateExpensesViews`, `BusinessFixedCostsViews`, `NotificationViews`) did not change.
- The three `yyyy-MM-dd HH:mm` formatters (`BankViews`, `SettingsController`, `TransactionViews`) are gone.
- Rule used for each date, as DESIGN.md says:
  - a date in a list or table row: `shortDate(date, today)` (`22 Dec`, the year when it is not this year), `today` from
    `accounts.today()`;
  - a date in a sentence, a message argument, a detail line or a field label: `longDate` (`5 January 2027`);
  - an `Instant`: `moment` (`5 January 2027, 07:10`).
- A date that is data stays ISO: `<input type="date">` values, hidden fields, URLs, `datetime` attributes, sort keys. Where a view
  record is both shown and read back (`FixedCostViews.Row`, `HistoryRow`, `FlagRow` read their ISO fields to draw the date tile
  and the paid date), the record keeps its ISO field and gets `expectedText()`, `nextDueText()`, `firstDueText()`, `endedOnText()`,
  `paidOnText()`, `bookedText()` for the page. Nothing parses a shown text back. Every other view record is shown only, so its
  field now holds the shown text.
- Rows that the domain hands to a template as they are (`CategoryService.OutOfScopeRow`: the account scope refusal, clear choices,
  own-IBAN refusal) now go through `CategoryViews.outOfScope`, which gives the template a `date`; the four templates iterate
  `scopeBlockRows` / `ownIbanBlockRows`.
- Months stay `YearMonth.toString()` where they are URL or link values. A month shown in a sentence (`debt.interest.yearFrom`)
  reads `December 2026`.
- Chart captions and detail rows (`LineChart`) read as long dates.
- A page that had no `today` got it from its controller (`accounts.today()`); `HistoryCleanupController`, `ToDoTabs` and
  `TransfersController` now take `AccountService` for it. No `LocalDate.now()` was added.

## Where long form stands in for a short one

A few lists have no `today` at hand and are not a table of many rows, so they show the long form: the advances page, transfer
proposals (a sentence), the monthly review's received rows, the investment and debt-link lists on an account, fixed-cost and
reservation detail lines. Say so in review if one of them should be `shortDate`; the change is one call each.

## Months

A month is not a date: months in a sentence or a heading (`2026-12` in the month headings of Income, Budgets and the reviews, the yearly
review's month cells, `budgets.planned.from`, `forecast.budgets.line`, `wealth.debts.countedFrom`) still read as `YearMonth.toString()`.
Only `debt.interest.yearFrom` was moved to `December 2026` because that line already carried a long date. A later issue can move the
others to `DateText.monthAndYear`; the guard matches `yyyy-mm-dd` only.

## Seen by the ui-checker, not changed here

At 1280 px the Date column of the transactions list is 5.75 rem wide (fixed table layout since #726) and its header "Date newest first"
overlaps the next header; the width is older than this change. Several detail lines still lack a space or a separator before a date
(`·` runs, the last fetch line); they are layout, not date wording. A non-breaking space inside a date would keep "15 December 2026" on
one line, but it would change every expected text, so it is left to a later issue.

## Guard

`DesignGuardTest.onlyDateTextFormatsADateOrATimeForAPage`: no file in `src/main/java/finances/web/` other than `DateText.java`
contains `DateTimeFormatter.ofPattern(` or `ISO_LOCAL_DATE` (a seeded example proves it fails). `DemoDataTest
.noPageOfTheDemoShowsADateInTheIsoForm`: no page of the full demo has `yyyy-mm-dd` in its text (tags, attributes, scripts and
comments removed), over the pages the structure check walks plus the To do tabs and the proposal pages.

## Tests that changed on purpose (hard rule 3)

- `DemoDataTest.everyPageAnswersAndShowsWhatTheCheckersLookFor`: the reservation line reads `€240.00 on 13 Dec` instead of the ISO
  date.
- `DemoDataTest` (bank consent): `Consent valid until` reads `5 January 2027`-style instead of ISO.
- Other page tests whose expected text carried an ISO date or an ISO moment are listed in the PR description.

No assertion was loosened. The data export (`finances.backup.DataExport`), the transactions CSV and everything under
`finances.money` are untouched.

## Left out

Every in/out amount through `AmountText.signed`: issue #823.
