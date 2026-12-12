# #671: Other income as a choice of the income filter

Part of the M9 bundle #694. Left out of #576 (`576-yearly-review-income-link.md`). The owner's answer is on the issue (planning round 7,
`plan-round-7.md`): yes.

## Decisions

- **The rows are `IncomeService.otherIncomeRows(from, to)`**, a third kind of the one private scan that already gave `countedForASource` and
  `countedAsIncome` (`Counts.SOURCES`, `OTHER`, `SOURCES_AND_OTHER`). Same `INCOMING_ROWS` `where`, same `IncomeAttribution` call, same `CATEGORISED`
  test as `IncomeService.month`: other income is an incoming row that counts for no source and has no split and no category (rule 1 of #120: a
  categorised one is a refund, not income). A row the owner unlinked ("no source") is other income, as on the income page. No rule in SQL.
- **The value is `?income=other`.** A word cannot be a source id, and `0`, a negative number or any other text stays an error (*this is not an
  income source*), never "no filter". `TransactionFilter.IncomeRows.OTHER` (source id 0, which no source has) marks the rows as other income, and
  `IncomeRows.other(ids)` / `isOther()` are the only ways to read it, so nothing compares with a bare 0.
- **The page.** The select always offers *Other income* after the sources (it is no longer left out when the owner has no source: other income
  exists without one). The summary line says *other income*. The totals, the CSV export and the links of the page keep the choice like they keep a
  source's (`form.income` is carried as it is).
- **Dates.** Like a source's rows, the rows are listed by *booking date* inside the filter's from/to, while the reviews count a payment for the month
  it is meant for. For other income the two agree (it always counts in its booking month), so the monthly review has no note; the yearly review shows its existing note.
- **The reviews.** The yearly review shows *Show the payments* beside *Other income* (the same link and the same months as a source's), and its note
  about booking dates is shown when there is a source or an other-income link. The monthly review links the month's other income to the first to last
  day of the month. Both links are left out when the figure is 0: there is nothing to show.

## Assertions

No existing assertion was changed.
