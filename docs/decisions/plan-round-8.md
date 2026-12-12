# Planning round 8 (M10): the choices

Round 8 plans M10 from the five follow-ups that M9 left behind. The owner asked on 2026-12-12 to take
the recommended option on every question; the lead chose below and gives the reason for each. The
owner has not yet tried M3 to M9 on a running installation: what that check turns up goes into M11.

## Shape

- **One small milestone, M10 "every page reads right"**: one age line that is wrong for good, and
  four places where a page hides or squeezes what it should show. No new area of the product, no
  change to `PRODUCT.md`.
- **Two rows**: #703 alone (it changes the age line of three overview blocks, a risky path), and one
  bundle #713 for the four page fixes, one pull request with one commit per part. `Parallel: 2`.

## Decisions on open issues

Each was the recommended option; the owner's standing instruction accepts it.

| Issue | Choice | Why |
|---|---|---|
| #703 the basis counts accounts that never receive transactions | **Yes**: an account counts in the basis of fixed costs, budgets and income only when it can deliver transactions: it is linked to a bank, or it has at least one transaction (delivered, imported or typed). An account that only ever has typed balances does not count. | A manual debt account would otherwise say *No transactions delivered yet* for good, a stale mark with nothing missing (hard rule 9 both ways). A linked account without a delivery still counts, so a real gap still shows. |
| #704 runway shows an empty *What this estimate assumed* | **Yes** | The same as #658 on the forecast. |
| #702 fixed costs list squeezes the name column at 360 px | **Yes**, cap the second grid track | A row 1,400 px tall with one letter per line. |
| #710 a refusal on the account page is out of sight | **Yes**: the refusal box also above the first card, with its link to the field, and the folded section with the form rendered open | The owner must see at once that nothing was saved; works without the local script. |
| #707 gross and put-in captions from the solid line | **Yes**, one rule for every history chart: *lowest* and *highest* describe the solid line, a dashed line is context | The same rule as #705, so every caption means the same thing. |

## Not in M10, stays open

Everything on the *Later* list of `docs/product/ROADMAP.md` (rounds 6 and 7), and #427 with the owner.
