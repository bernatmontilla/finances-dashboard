# 748: income proposals on a page of their own

Issue #748, following #727 (fixed costs) and the *A Plan page* picture in `docs/product/DESIGN.md`.

- `GET /income/proposals` holds the open proposals (with their payments, *Add as income source*,
  *Not an income source*) and the hidden ones (*Undo*). `/income` shows one line with the count
  (`id="proposals"` kept, so old `/income#proposals` links still land on it); with only hidden
  ones the line is quiet and reads *Hidden proposals*; with neither there is no line.
- No figure changes: proposals count in no total, every proposal keeps its age line.
- Reject and undo come back to `/income/proposals`; `from=todo` still comes back to the To do tab.
  A refusal shows the proposals page with status 400 (it used to show the month page).
- Today's line links straight to `/income/proposals`, as Transfers does. The assertions on the
  old `/income#proposals` href in `TodayViewsTest`, `OverviewPagesTest` and `IncomePagesTest`
  changed because the spec changes that behaviour (hard rule 3). The proposal tests of
  `IncomePagesTest` read `/income/proposals` instead of `/income` for the same reason.
- To do, *Income* tab: the cards stay; a muted link line to the page follows them, also when only
  hidden proposals exist (after the empty-tab line).
- The add form opened from a proposal still returns to `/income` on Save and Cancel (#762).
