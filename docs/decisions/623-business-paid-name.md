# 623: the chosen name of "Paid by the business" survives a remove and re-create

Answer on #300 (the owner's standing instruction of 2026-12-05): the last chosen name of the built-in income source is kept as one stored
value, and a source that is removed and made again takes it back, so a rename is never silently lost. #622 built the rest of #300 the other way
(re-created under the default name); this changes that part.

- **Where it is stored:** a new table `business_paid_name` (migration V57; V56 belongs to #627), at most one row (`id = 1`), the name and when it was set. There is no
  general settings row for income, and `notification_settings` is about something else; a one-row table is the same thing as a nullable column and
  keeps the value away from `income_source`, whose row is deleted by a remove. No row means no name was ever chosen.
- **Written:** only by `IncomeService.renameBuiltIn`, in the same transaction as the rename, after the name passed the same checks (so a refused
  name changes nothing). The last rename wins.
- **Read:** `IncomeService.ensureBusinessPaidSource` takes the stored name for a source it creates again, else `BUSINESS_PAID_NAME`. A source that
  already exists is never touched, so ensuring is still idempotent.
- **Backup and restore:** the table is in the database file, so a backup holds it and a restore brings it back. An older backup (version 56 or
  lower) restores with the table empty; the migration then copies the name of a source that was already renamed (#300) into the table, so a rename
  made before the table existed is kept too (it is found by the built-in marker and a non-empty `changed_at`; a source never renamed leaves no row).
- **Data export:** unchanged. No settings row of this kind is exported, and the name is already a value of `income_sources.csv`
  (`docs/contracts/data-export-csv.md` stays as it is).
- **Not changed:** the migration V30 still inserts the default name for an installation that held expenses before the built-in source existed;
  nothing was renamed then.
