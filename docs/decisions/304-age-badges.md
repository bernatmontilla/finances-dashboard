# 304: age badges and the shared fold fragments

The age next to a figure is a small badge ("today", "yesterday", "3 d", "2 w"). Hard rule 9 holds: the age is smaller, not gone, and a stale figure
keeps its own red badge with the word.

- **The rule** (`ShortAge.of`, unit tested): 0 days is today, 1 is yesterday, 2 to 13 are days, 14 and more are whole weeks rounded down (14 to
  20 is "2 w"). A negative count is today. The badge never shows a time of day.
- **One fragment, `ageBadge(view, dateKey, explainKey, extraClass)`**, for a `BalanceView`, a `DeliveryView` and an `AgeView`. The summary is the
  short age; the date line, the long phrase ("(5 days ago)", "(today 07:10)"), an optional sentence and the "bank gave no age" note are in the
  part that opens and in the `title`. The long phrase moved there, it was not dropped, so the bank's time of day stays reachable.
  `.fetched` keeps its star (decision 78). The "type X, not the booked balance" note is unchanged: it stays visible next to the amount.
- **Labels stay outside the badge** as plain text ("Oldest part:", "Transactions", "Matched against transactions", "The list is as of"). The
  `*.short` message keys became `*.label` keys without the age; `privateexpenses.asOf` became `privateexpenses.asOf.label`.
- **Stale stays its own fragment and badge.** Its markup is unchanged; only its look changed (same pill shape as the age badge, `--over` on
  `--over-bg`, already checked by `ContrastGuardTest`). A stale figure shows both its age and the red word. A combined red age badge would need
  every call site to pass the stale view; it is filed as a follow-up idea (#364).
- **Tap target.** The badge, stale and help summaries are 44 px high and wide; the pill is drawn inside by `::before`. No script.
- **`fold(labelKey, body)` and `help(nameKey, textKey)`** are added and used on no page yet; a test-scope template
  (`src/test/resources/templates/fragment-check.html`) renders them. The first was meant to be called `details`, but a fragment name is also a
  selector for the HTML element of that name, so `details` would select every `<details>` (the same trap as `nav`): never name a fragment
  like an element.
- **The badge is marked with `data-badge`, not a new class**, so the explanation folds of the monthly review (which reuse `class="age"`) keep their
  look until their own row, and the assertions on `class="age muted headline-age"` stay as they were.
- **Not done:** folding explanations on the pages (#361), the monthly-review folds (#362).

## Changed assertions (hard rule 3), only where the age text moved into the badge

- `LayoutPagesTest.anAgeIsOnePhraseAndItsDateOpensOnTapOrHover` is now `anAgeIsASmallBadge…`: the summary is `today`, and `(today)` and the date are
  inside. (The spec's list did not name it; it is the same move.)
- `BudgetPagesTest` (two), `FixedCostsPagesTest` (two), `IncomePagesTest`, `TransactionsPagesTest`: `<summary>Label (today)</summary>` became the label
  followed by a `<summary>today</summary>` badge.
- `PrivateExpensesPagesTest` (not in the spec's list): `The list is as of (today 06:00)` became the label followed by the badge, with `(today 06:00)`
  in its open part.
- Unchanged and still passing: `(today)`, `(5 days ago)`, `(20 days ago)` and `Transactions delivered <date>` checks (they find the open part and the title).
