# Planning round 6 (M8): the choices

Round 6 plans M8 from the open issues that M3 to M7 left behind, plus one request from the owner
(*Yours in total*). The owner asked on 2026-12-09 to take the recommended option on every question;
the lead chose below and gives the reason for each. The owner had not yet tried M3 to M7 on a
running installation: what that check turns up goes into M9.

## Shape

- **One milestone, M8 "loose ends"**: first what can show a wrong number, then the gaps a user would
  notice, then tidying. No new area of the product except *Yours in total*.
- **One pull request per lane area**, as in M7: 15 bundle issues, each one pull request with one
  commit and one `Fixes` line per part. A part that needs the owner is left out of its bundle with
  the question on that part's issue. `Parallel: 6`.
- **The look bundle goes first**: it touches about 15 templates and `app.css`, so the bundles that
  change the same pages wait for it rather than merge into it.
- Issues that only add an export file follow `docs/contracts/data-export-csv.md`: new files and new
  columns at the end only, so an older backup still restores (hard rule 4).

## The owner's request: Yours in total

The owner, on 2026-12-05: *Business available* "is also my money". The two headline numbers stay as
they are and stay side by side. Below them, folded, one line **Yours in total** = *Private free to
spend* + *Business available*:
- shown only when both numbers are shown (a hidden number hides the total, with the reason);
- its age is the older of the two; it is stale when either is stale, and says which;
- not used by the forecast, runway, budgets or a notification;
- it replaces nothing: paying yourself from the business account is still how business money
  becomes free to spend.

This changes decision 19 ("no page shows their sum") and the *Overview* line of `PRODUCT.md`. It is
a product change the owner asked for; no must-hold rule changes (each part keeps its age).

## Decisions on open issues

Each was the recommended option; the owner's standing instruction of 2026-12-09 accepts it.

| Issue | Choice | Why |
|---|---|---|
| #558 calculated debt balance in net worth | **Later** | Reverses the owner's answer 3 on #287; wait for the acceptance check of the debt pages. |
| #559 payoff from the calculated balance | **Later**, with #558 | The payoff follows whichever balance net worth uses. |
| #562 link debt payments without a confirm | **No** for now | Reverses the owner's answer 1 on #287 (confirm each). Stays open for M9. |
| #568 widen the form style guard | **Close**, duplicate of #474 | Same work. |
| #569 automated colour and tap-target check | **Close** | Needs a browser in CI, a new dependency; the guard tests and the `ui-checker` cover it. |
| #576 income filter follow-ups | **Yes** | The link from the yearly review filters by income source and booking year, and the page says that a payment booked in another year may be missing. |
| #588 rule on the hint alone | **Later** | Needs a table rebuild of `category_rule`; wait until hints prove useful. |
| #591 a hint on bank and CSV rows | **Close** | No source delivers one; reopen if one ever does. |
| #599 Business available history in the export | **No**, close | Derived data, as decision 276 says; the backup holds it. |
| #600 record after closing from a payment link | **Check, close if done** | The triage found every close path records; the bundle confirms with a test. |
| #601 Private free to spend history | **Yes** | Same pattern as the business one; pairs with *Yours in total*. |
| #610 extra names per account | **Later** | Migration and export change; first see whether by-name proposals (#229) are enough. |
| #621 forecast without *Paid by the business* | **No**, close | Decision 296: the expense it pays is in the category average, so leaving out the income would lower the forecast wrongly. |
| #624 a port change is a change of source | **No**, close | The owner chose scheme, host and path (#45); changing the fingerprint would set apart stored values on installs that use a port. |
| #626 address change for the other two sources | **Yes** | Same behaviour as the after-tax source. Private expenses carry the owner's choices: nothing the owner entered is deleted (hard rule 10); intake asks if that cannot hold. |
| #189 demo: `--keep` or named scenarios | **Both** | `--keep` keeps a new temporary folder and prints its path; scenarios *full*, *empty*, *negative*, *stale*. Test scope only. |
| #361 fold explanations, page by page | **Close** | Done by the M6/M7 restyles; the one page left, the build-up, goes into #475. |
| #372 inbox keyboard shortcuts | **Close**, duplicate of #403 (built in #571) | |
| #398 the review inbox in the new style | **Close**, duplicate of #475 | |
| #483 history of a fixed cost's schedule | **Later** | Schema change for a rare case. |
| #482 fixed costs that are transfers, by name or by hand | **By hand only**: a switch on the fixed cost's form (migration); its own row after #634 | Exact and visible; nothing guessed from a name (asked by the #634 worker). |
| #484 links after a fixed cost's end date | **Yes** | Links made by matching after the end date are dropped; links set by hand stay (hard rule 10). |
| #485 money warnings after *Sync now* | **Yes** | Same as the other checks (round 5, answer 4); still once per episode. |
| #486 data-problem check after a first sync | **Yes** after a bank link's first sync; **no** after a source's *Test* button | A test is not a failure that lasted two days. |
| #489 the export follows the chosen sort | **No**, close | The transactions CSV contract says newest first; tools read it that way. |
| #490 index for the sorts | **Later** | Only when real data shows a slow sort. |
| #494 tool fixed costs in forecast, budgets, runway | **No**, close | PRODUCT: shown only; the after-tax amount already counts them. |
| #495 notes and categories on tool fixed costs | **Later** | Migration for little use while they are shown only. |
| #507 transfers out of the by-rule count | **Close**, done in #571 | |
| #508 daily matching with sync switched off | **Yes** | Round 5, answer 3: the daily run catches up even without a sync. |
| #509 clean fields, transfers, categories daily | **No**, close | Nothing changes them without new data; start-up and restore already run them. |
| #511 off-step spacing values | **Round** each to the nearest step | Fewer values, the look barely changes. |
| #518 a repayment larger than the advances | **Yes** | The rest of the repayment counts as it would without the link (income). |
| #523 write the CSV zip to a file first | **No**, close | Decision 163, nothing on disk; #522 removes the long-held connection. |
| #535 balance days around a refused row | **Yes** | Store every day except the one with the refused row, and say which day was left out. Changes decision 266. |
| #536 warn for a rule with no account limit | **No**, close | Decision 359: such a rule never contradicts a scope. |
| #538 archive guard ignores a rule that cannot match | **Yes** | |
| #427 the PR labels workflow never starts | **Owner** | Needs the startup error from GitHub's run page; auto-merge already sets `risk:*`. |

## Not in M8, stays open

#558, #559, #562, #483, #490, #495, #588, #610 (and #427 with the owner).
