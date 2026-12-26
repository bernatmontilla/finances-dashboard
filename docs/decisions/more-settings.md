# Settings for what the app does by itself, and for what Today shows

Fixed until now, or only in the configuration of the installation: when a category is *well above usual*, after how many equal choices a payment is
filed without asking, the time of the daily update, how old a balance may get, and which blocks *Today* shows. The owner can change each of them now.

- **One table with one row**, `automation_settings`, written only by `AutomationSettings`. `NULL` means the owner set nothing and the configuration
  property applies exactly as before, as in `210-forecast-threshold-in-settings.md`; a stored value wins, and emptying the field goes back. It is
  read on every use and never cached, because a restore swaps the database under a running application.
- **Well above usual has three steps, not three numbers**: *Less often* (twice the usual, 60.00, a third of a usual month, 4 payments), *Normal*
  (as it was: half more, 30.00, a fifth, 3 payments), *Sooner* (a quarter more, 15.00, a tenth, 2 payments). Four separate numbers would ask the
  owner to tune a formula. The amounts are in the
  currency of the installation. *Today* and the notification keep using the same rule (`SpendingSignals.high`).
- **Automatic filing**: after 1, 2 (as it was) or 3 separate equal choices, or never. Saving files what waits at once. Nothing that was filed is
  taken back, also not by *never*: those payments have the right category in the owner's eyes until one is corrected.
- **Daily update**: `SyncScheduler` asks for the time at every run and is told to plan again when the owner saves. If the stored time cannot be
  read, the configured one is used, so a daily run is always planned.
- **Age limits**: the four kinds of account in days (1 to 400) and a linked account in hours (26 to 336). Below 26 hours a figure would be marked as out of
  date every day before the next update. The limits of the three sources stay configuration only: they follow how often the other tool calculates.
  Hard rule 9 stands: a limit can be longer, but no figure loses its age.
- **What Today shows**: eight blocks, stored as one text column `appearance.today_blocks` (names in order, `-` before a hidden one). An unknown name is
  ignored and a missing one is shown at the end, so a block added later appears by itself. *What needs you*, with what is out of date, can be moved
  and never hidden. A hidden block is not worked out, so hiding one also makes the page lighter. The accounts block appears in spite of being
  hidden while there is no account, because that is where the first one is added. Warnings inside a hidden block (a business fixed cost that is
  overdue, a budget that is used up) are hidden with it, and the form says so: moving them to *What needs you* would bring back what was hidden.
- **Up and Down are submit buttons**, so ordering works without a script and with a keyboard; each of them stores the ticks as well, and has the
  focus again after the page came back. Enter in the form saves and moves nothing: its first button is a hidden *Save*.
- **Sync now** is also under *Bank and sources*, because the card on *Today* that has it can be hidden.
- **A restore and its undo plan the daily update again**, because the other data may hold another time.
- **Data export**: `automation_settings.csv` is the new last file and `today_blocks` the new last column of `appearance.csv`
  (`docs/contracts/data-export-csv.md`). The assertions that pinned the old last file, the number of files and the last column now name the new ones.
- **Text**: "you had chosen the same category twice" is no longer always true, so the three places that said it do not name a number any more.
