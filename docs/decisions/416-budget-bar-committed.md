# 416: budget bar shows committed fixed costs as a second segment

On the Budgets page a bar now draws what was spent and what is committed to fixed costs still to come (decision 194) apart. No figure,
route, stored row, migration, dependency or script changes; the overview card is left alone (#417).

- **Drawn amount**: `BudgetProgress.drawnPercent()` is `floor((max(spent, 0) + committed) * 100 / limit)`, with `Math.*Exact`. It is a method,
  not a record component, so `BudgetProgress` equality and every other reader stay as they were. Percent, pace, near and over still read spent
  (and committed for near/over) as before; the `budgets.percent` text is unchanged.
- **View**: `RowView` carries `drawnPercent`. `committedBar()` is `max(0, min(100, drawnPercent) - bar())`: the spent part first (`bar()`, as
  #312), the committed part after it, the whole never longer than the bar. A budget already full from spent alone, nothing committed, a past
  month (committed is 0 there) or a committed share that rounds to 0% draws no segment and no swatch. The view does no money arithmetic.
- **Markup**: one `<rect class="committed">` in the existing `<svg class="budget-bar">`, `x`/`width` set with `th:attr` (never `style=`),
  half the bar's height and centred (`y=1 height=2` in the 4-high viewBox). Slate through `var(--planned)`; `ContrastGuardTest` already checks
  it.
- **Not colour alone**: the words ("€100.00 of €400.00", "€25.00 committed to fixed costs") carry the meaning; the committed segment also
  differs in shape (thin, centred). An `aria-hidden` swatch of the same shape (`.committed-swatch`) sits in front of the committed line, shown
  only when the segment is. Bar and swatch stay `aria-hidden`.
- **Left out**: the segment on the overview Budgets card (#417); overdue versus due-later committed in the bar (#388).
