# 387: Propose a category for every uncategorised fixed cost in bulk

Left out of #194 (`194-fixed-costs-committed.md`), which offers the category of a fixed cost's newest matched payment one fixed cost at a time,
in its form.

## Where: the fixed costs page, not the Inbox

The issue says "for example on the Inbox". The Inbox is defined in `docs/product/PRODUCT.md` as the transactions without a category, one row per
transaction, with its own count in the menu, its start date and its digest line; a fixed cost is not a row of it, and adding one would change what
the Inbox and its count mean. The fixed costs page is where a fixed cost's category is set (`fixed-cost-form.html`) and where the rest of the
bulk answers of the page live (proposals, rejections). So:

- a notice at the top of the fixed costs page, only when something is proposed: *N fixed costs can get a category: check the proposals*;
- a page of its own, `GET /fixed-costs/categories`, in the same two steps as the Inbox's *Accept all* (`review-accept-all.html`): it lists every
  proposal (fixed cost, amount, scope, category) and nothing is stored by looking at it;
- `POST /fixed-costs/categories` with one `pick=<fixed cost>:<category>` per row stores exactly what was shown, then the fixed costs page says how
  many got a category.

The owner can move the entry point to the Inbox later without touching the rules: they are in `FixedCostService`, not the page.

## What is proposed

`FixedCostService.categoryProposals()`: for every fixed cost with no category that has not ended, `offeredCategory` (the category of its newest
matched transaction as the owner sees it, offered only for a transaction that is not split and not a transfer, and when the category is active
and fits the scope, #194 and #422). A fixed cost with nothing to offer is not listed; it is not counted either.

## What confirming does (hard rule 10)

`acceptCategoryProposals(picks)` is the owner's save of the category, for several fixed costs at once, in one transaction. Each pick must still be
what is proposed now: the fixed cost has no category, has not ended and the category is the one offered. Otherwise nothing is stored and the
page is shown again with `CATEGORY_NOT_OFFERED` ("the proposals changed since they were shown"): a category the owner set in another tab is never
replaced. Only `fixed_cost.category_id` and `changed_at` are written; matching, ticks and links are untouched. No rule, sync or import writes a
category (#194 still holds), and no new table, migration or export column is needed.

## Left out

Proposing for fixed costs that have no matched payment (nothing to base it on), and a link from the Inbox.
