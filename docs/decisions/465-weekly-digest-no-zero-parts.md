# 465: the weekly digest leaves out zero parts of the sentence

Part of the M7 notifications bundle (#546). The digest is `322-weekly-digest.md`, whose sentence always named all three counts, also *0 transfer
proposals*.

## What changed

- **A part whose count is zero is left out**: the sentence names only what waits. The three parts keep their order (inbox rows, transfer proposals,
  fixed-cost proposals), singular and plural as before, joined with commas.
  - 3 / 1 / 2: *3 transactions to sort, 1 transfer proposal, 2 fixed-cost proposals waiting.* (the same as before)
  - 3 / 0 / 2: *3 transactions to sort, 2 fixed-cost proposals waiting.*
  - 0 / 1 / 0: *1 transfer proposal waiting.*
- **Only inbox rows wait**: *3 transactions to sort.* The closing word *waiting* is dropped there because *to sort* already says it
  (*3 transactions to sort waiting* is not English). Every other combination ends with *waiting*.
- **All zero**: the notifier still sends nothing, as decision 322 says. The builder, if called anyway, says *Nothing is waiting.* instead of an empty
  sentence.
- The text keys are three parts (`notification.weeklyDigest.toSort`, `.transferProposals`, `.fixedCostProposals`) and the two closings; the old
  one-line key with `choice` for zero is gone. Texts stay in `messages.properties`.
- Still counts only: the same with *include amounts and names* on or off; `NotificationPrivacyTest` has the fixture as before.

## Contracts (hard rule 4)

No migration, setting, export or backup change. The text of a digest with a zero part changes by intent; tests changed with the spec, not loosened:
the singular/plural case (*1 transaction to sort, 1 fixed-cost proposal waiting.*) and the late-send case (*2 transactions to sort.*) in
`WeeklyDigestNotifierTest`, plus a test of every combination.
