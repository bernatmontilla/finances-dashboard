# 662: a Transfer mark on the rows of the fixed costs list

Bundle #695, planning round 7. Left out of #482.

- **One question decides.** A row is marked when its id is in `FixedCostService.transferCosts()`: the hand switch of #482 **or** the own-IBAN
  rule of #422. The list does not work out a second rule; the mark and `committed()` can never disagree.
- **Read once per page.** The controller reads the set once and hands it to the view builder (`FixedCostViews.row(..., transfers)`); the
  overview and the other callers pass nothing and show no mark.
- **A word, not a colour.** The row says "Transfer to your own account: it counts in no budget" in plain text (`fixedcosts.transfer`), in the
  name cell of a running cost and in the details line of a paused or ended one. No new colour.
- **No new storage, no new route.** The mark is shown, not written; hard rule 10 is not touched.
