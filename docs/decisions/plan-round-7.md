# Planning round 7 (M9): the choices

Round 7 plans M9 from the follow-ups that M8 left behind. The owner asked on 2026-12-12 to take the
recommended option on every question; the lead chose below and gives the reason for each. The owner
has not yet tried M3 to M8 on a running installation, so nothing here changes the product: what that
check turns up goes into M10.

## Shape

- **One milestone, M9 "honest and finished"**: first what shows a wrong or missing fact on a page,
  then what looks broken, then small gaps. No new area of the product, no change to `PRODUCT.md`.
- **One pull request per lane area**, as in M7 and M8: five bundle issues, each one pull request
  with one commit and one `Fixes` line per part. A part that needs the owner is left out of its
  bundle with the question on that part's issue. `Parallel: 5`.
- **Migrations take the next free number on `main` when the pull request is ready**, the first
  ready first (as in M8). None of the parts is expected to need one.
- Everything left open waits for real use: the acceptance checks of M3 to M8, a real bookkeeping
  tool behind the two sources, real investment transfers.

## Decisions on open issues

Each was the recommended option; the owner's standing instruction accepts it.

| Issue | Choice | Why |
|---|---|---|
| #656 demo says *No transactions delivered yet* | **Yes**, root cause first | A wrong age line is a hard-rule-9 question. If the app reads the wrong record, fix the app; if only the demo lacks a delivery record, seed one (test scope). |
| #657 expired consent not in *Needs you* | **Yes** | An expired consent makes a figure stale; the overview says why and offers *Renew*, next to the consent that ends soon. |
| #658 empty *What this estimate assumed* | **Yes** | Hide the section when there is no estimate. |
| #666 reserved line on the private history | **Yes** | Same as the business history (#598), with the private words. |
| #651 field errors next to the field | **Yes** | WCAG 2.2 AA; the pattern exists (Settings, reservation close). One page test per form. |
| #673 failed fetch rows overlap at 360 px | **Yes** | Every `.runs` list (every source and the bank sync runs), checked with the `ui-checker`. |
| #677 categorised or split incoming rows in income detection | **Yes** | Rule 1 of #120: a categorised incoming row is a refund, not income. Only proposals change; a confirmed income source and its counted rows stay as they are. |
| #671 *Other income* in the income filter | **Yes** | The reviews show *Other income*; the filter makes it checkable. The rows come from `IncomeService`, not a copy of its rule in SQL. |
| #678 one payer, repeating plus irregular | **Later** | Needs real income to see whether it happens; the owner can add the second source by hand. |
| #676 expected amounts for later months | **Later** | Irregular income has no reliable next month; the owner can enter one by hand. |
| #662 a Transfer mark on the fixed costs list | **Yes** | Makes the hand mark of #482 visible where the list is read. |
| #664 the demo has a hand-marked transfer | **Yes**, with #662 | So the mark can be seen in the demo. |
| #660 transfer by counterparty name | **No**, close | Round 6: nothing guessed from a name (#482). |
| #661 transfer mark from matched transactions | **No**, close | The hand mark is the truth; decision 422 keeps *committed* about charges still to come. |
| #663 receiving own account on the form | **Later** | A migration to feed forecast rules nobody has missed yet. |
| #685 fetch right after a source-change answer | **Yes** | One fetch, started by the owner's own answer, so the stale state ends at once; the same for every source that asks the question. |
| #684 old category reattaches to a reused id | **No**, close | The owner chose this in #626: nothing the owner entered is lost (hard rule 10). |
| #689 a flow typed by hand hides an own row | **No**, close | A hand-typed flow has no transaction to pair with; hiding a row by guessing could hide a real deposit. The proposal stays and the owner rejects it. |
| #690 the 7-day window for investment flows | **Later** | Change it only against how real transfers arrive. |
| #670 choose the order of the review inbox | **No**, close | The inbox is a queue worked newest first; another order breaks the redirect after each action and the keyboard flow. |
| #493 match tool fixed costs with own ones | **Later** (decided 2026-12-11) | After a real bookkeeping tool has been tried; the answers on the issue are the starting point. |
| #558, #559, #562, #483, #490, #495, #588, #610 | **Later**, as in round 6 | Nothing new since round 6: they wait for the acceptance checks or real data. |
| #427 the PR labels workflow never starts | **Owner** | Needs the startup error from GitHub's run page. |

## Not in M9, stays open

#678, #676, #663, #690, #493, #558, #559, #562, #483, #490, #495, #588, #610 (and #427 with the owner).
