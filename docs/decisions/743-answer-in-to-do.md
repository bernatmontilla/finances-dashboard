# 743: the To do tabs answer transfers, fixed costs and income on the tab

Part of M11. Picture and pattern: the decision cards of #727 (`docs/decisions/727-plan-fixed-costs.md`).
Where an answer is given changes; how proposals and flags are found, the rules, the routes and every
figure do not.

## What was decided

- **Same routes, same fields, same services.** A card posts to the route that already existed
  (`/transfers/proposals/pair|reject`, `/fixed-costs/{id}/mark-paid|skip|take-over-amount|keep-amount`,
  `/income/proposals/{id}/reject`) and adds `from=todo`. No new POST route.
- **Where a post returns.** A successful answer with `from=todo` redirects to the tab it came from
  (`/review/transfers`, `/review/fixed-costs`, `/review/income`). A refusal is shown where it always
  was (the proposals page, the fixed costs list with 400, the income month page): rendering the To do
  tab from three other controllers would duplicate its model, and a refusal is rare (a stale answer).
  Without `from`, or with another value, nothing changed.
- **Transfers tab**: one card per `TransferService.proposals()` entry, drawn from
  `TransfersController.view` (now package-private). *Pair* is the filled button, *Not a pair* is outlined.
  Rejected pairs and *Propose again* stay on `/transfers/proposals`; the tab links to it quietly.
- **Fixed costs tab**: the list's decision cards (`FixedCostViews.decisions`), drawn with the same
  `decisionCard` fragment. The fragment now writes the hidden `from` whenever the model names
  one (`fromPage`), not only on the cost's own page; the list sets none, so it is unchanged. A
  missing charge keeps *More* (the cost's page, where *End* is). Fixed-cost proposals stay on
  `/fixed-costs/proposals`: the tab shows one line with the count and a link, since adding one needs a
  form (left out, #758).
- **Income tab**: one card per `IncomeProposalService.proposals()` entry (`IncomeViews.proposalRow`):
  name, amount, rhythm or *irregular*, how often seen and the latest booked date (its age).
  *Add as income source* is a link, not a one-tap store: it opens the pre-filled form (the step where
  the owner checks what was guessed, #167) with `from=todo`; saving goes back to the tab, a refused
  save shows the form again with `from=todo` kept, and *Cancel* leads back to the tab.
- **`FixedCostGroups`**: the building of the fixed costs groups (flags, stale marks, transfer costs)
  moved out of `FixedCostsController` into one package-private component, used by the list, the cost's
  page and the tab, so the three cannot drift apart. It returns what the controller computed before.
- **The tab's shape**: a one-line count (the same sentence as the overview) over the cards; no cards
  and the old one-line sentence when nothing waits. The *Look at… / Open…* button and its three
  messages are gone (nothing else used them). The tab counts are the same sums as before.
- The group above the Categorise card, when it is own-account transfers, now links to
  `/review/transfers` instead of `/transfers/proposals`.
- One filled button per card; no more than two actions per card here. Cards use `decision-grid` (one
  column at 360 px, a grid from 48 rem).
- A GET writes nothing (hard rule 10); no figure changes (hard rule 9 still holds: the income card
  shows the latest booked date).

## Tests

`TransfersPagesTest`, `FixedCostPagePagesTest` and `IncomePagesTest` have the new cases: cards and
forms on each tab, the redirect with and without `from`, a refusal with `from=todo`, the proposals-only
line and the income form's `from` through a refusal. No existing assertion changed.
