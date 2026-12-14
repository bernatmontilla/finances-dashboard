# 727: the fixed costs page leads with its number and its decisions; a page per fixed cost

First slice of #727 (M11). Picture: `docs/product/design/fixed-costs.html`; pattern: *A Plan page* in
`docs/product/DESIGN.md`. Where things are and how they look change; no figure, domain rule or
existing URL does.

## What was decided

- **List** (`/fixed-costs`): title with the one filled *Add* button, the group's tabs, *N need a
  decision* (one decision card per flag), then one section per scope: a summary card (*Still to come
  in <Month>* = `FixedCostSummary.stillToComeTotal()`, per month and per year, *n of m paid*, the age
  through `fixedBasis`), *Still to come*, *Paid* and two folds (*Not this month*, *Paused and
  ended*). A row is one link to the cost's page, with a date tile, and holds no form.
- **Decision cards** answer a flag with the same routes and fields as before: *Mark as paid*,
  *Skip <Month>*, *Use <new>*, *Keep <old>*; a missing one also has *More* (list) or *End this
  fixed cost* (page).
- **A page per fixed cost** (`GET /fixed-costs/{id}`): this month, the decision cards, the facts, every
  action, the past months. Built from `FixedCostViews.group(...)` of the cost's scope, so no new
  service call. An ended cost has a page too (it is resumed there); an unknown id is a 404.
- **Where a post returns**: a form on the cost's page also posts `from=page`; `act` then redirects to
  `/fixed-costs/{id}` and shows a refusal on that page (400). Without `from` nothing changed.
- **Proposals** (found in transactions, hidden ones) moved to `GET /fixed-costs/proposals`; their four
  posts redirect there. The list has one line with the count (`id="proposals"`), shown also as a
  quiet *Hidden proposals* when only rejections or exclusions exist. To do's *Fixed costs* tab keeps
  linking to `/fixed-costs`, so they stay reachable from To do.
- **n of m paid** counts rows: paid, over paid plus still to come of that scope's running costs.
  Skipped and not-this-month ones have no charge expected this month, so they are left out of m.
- **One summary card per scope**: adding private and business into one total would be a new figure.
- A row with a decision is also in its section, so the rows under *Still to come* add up to the total.
- Dates: `DateText.tileDay`, `tileMonth` and `monthName` (unit tested); no template formats a date.
- Old links keep working: rows keep `id="fixed-cost-{id}"`; the account page, the transaction page and
  the monthly review now link straight to the cost's page.
- The *sort* line stays (once per scope with more than one running cost); the intro and the hint of
  the page are behind one *Details* fold.

## Left out (filed)

#747 (the other Plan pages), #748 (income proposals as a count line), #749 (the forms return to the
cost's page).

## Tests that changed (hard rule 3)

The expectations below follow what the page shows now; none was loosened to pass. See the PR
description for the list per test class.
