# 848: the add button of a proposal row is outlined

*Easy to read* rule 1 (`docs/product/DESIGN.md`): one filled button per page or card. The rows of
`/fixed-costs/proposals` are not cards, so one filled *Add as fixed cost* per row put several filled
buttons on one page (found in the hand check of #839).

**Decision:** the add link of a proposal row is `button outlined`, on `/fixed-costs/proposals` and on
`/income/proposals` (same markup, same rule). *Add* and *Not a fixed cost* / *Not an income source*
are the answers to one question, and DESIGN.md gives outlined to "the other answers". No card per
row: the rows keep the `ul.rows` grid that `RowLayoutPagesTest` pins. The outlined look does not
depend on how many proposals there are.

The decision cards in *To do* are untouched: each is a card with exactly one filled button.

**Test change (hard rule 3):** `IncomePagesTest.aProposalIsShownWith...` asserted exactly one
`button filled` on `/income/proposals`; the spec changes that behaviour, so it now asserts no
`filled` and one outlined add link. New tests cover one and two proposals on both pages.

Left out: `/transfers/proposals` (*Pair* has no class), filed as #857.
