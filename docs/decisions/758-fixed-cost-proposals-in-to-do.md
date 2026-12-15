# 758: fixed-cost proposals are answered on the To do Fixed costs tab

Part of M11, the same pattern as #743 for transfers and income (`docs/decisions/743-answer-in-to-do.md`).
How proposals are found, the rules, the routes and every figure do not change.

## What was decided

- **Same routes, same fields, same service.** *Add as fixed cost* is a link to
  `/fixed-costs/new?proposal=<id>&from=todo`; *Not a fixed cost* posts to
  `/fixed-costs/proposals/{id}/reject` with a hidden `from=todo`. No new POST route.
- **Adding opens the form** (not a one-tap store): it is the step where the guessed scope, account and
  category are checked (#71, #194). Saving with `from=todo` goes back to `/review/fixed-costs`; a refused save
  shows the form again with `from=todo` kept (status 400); *Cancel* and the back link lead to the tab. A stale
  card (`PROPOSAL_NOT_OPEN`) keeps `from=todo` too. The edit form and the debt form never carry `from`.
  Any other value of `from` changes nothing.
- **Reject with `from=todo`** goes back to the tab; a refusal is still shown on the proposals page (400).
- **The card** (`fixedCostProposalCard`): label, name and amount, rhythm, scope and number of charges, and the
  latest booked date (the figure's age, hard rule 9). The proposed account and the charge list stay on the
  proposals page (the form pre-selects the account anyway).
- **The tab**: proposal cards follow the flag cards in the same `decision-grid`. The one-line count
  (`review.tab.fixedCosts.proposals`) is gone, the cards replace it. A quiet link to `/fixed-costs/proposals`
  shows when there is a proposal, a rejection or an exclusion, since excluding a charge and undoing a
  rejection live only there. The tab count and heading sentence are unchanged.

## Existing assertion changed (hard rule 3)

`theToDoTabWithOnlyProposalsShowsTheCountLineAndNoCard` asserted the count line and no card; the spec of #758
replaces it with a card and no count line, covered by `theToDoTabShowsAnOpenProposalAsACardAndNoCountLine`.
Every other assertion is unchanged.

## Left out

Excluding a charge or undoing a rejection from the tab (#808) and the proposed account on the card (#809).
