# 88: categories and local rules that set them

## What was decided

- **Storage follows #81's split.** What a rule gave a transaction is derived data, so it is columns on `transactions`
  (`rule_category_id`, `rule_id`, `rules_checked`). What the owner enters is in tables of its own that a delivery never writes
  (hard rule 10): `category`, `category_rule` and `transaction_category` (a category chosen by hand, like `transaction_note`).
  The backup is the whole database file, so all of it is in it; an older backup restores and gets the starter categories from
  the migration.
- **The category of a row is `coalesce(hand choice, rule_category_id)`.** A hand choice always wins and nothing but the owner
  removes it. Rows with a hand choice are still looked at by the rules (their rule columns are filled), but the hand choice is shown
  and filtered. Removing a hand choice runs the rules on that one row at once.
- **Rules**: the clean counterparty *contains* the rule's text (ignoring case and spacing, so it also works with names that were cut
  off), the IBAN is *equal* (clean IBAN, else the delivered one), the description has *all* the words in any order. Every part that is set
  must hold; limits are an account, a scope and a direction (an amount of zero has none). The first rule in position order wins.
- **A category's scope limits where it can be used**: a category for one scope is never set on an account of the other scope, by hand
  or by a rule, and the rule form refuses a limit that contradicts it. That is the only meaning "a scope or both" can have before budgets arrive.
- **No starter rules.** A pattern every installation can use (a transfer between own accounts) belongs to #96, and a merchant name may not
  be in the repository. The starter *categories* are English data in the migration, not message keys: once renamed they are the owner's.
- **When rules run**: on each row once (`rules_checked = 0`) after every sync and import, and once at start-up on a daemon thread
  (after the clean fields are derived). Reads of a batch are outside a write transaction, each batch of 500 is written in its own
  transaction whose first statement is a write (as `CleaningService`).
- **A changed rule changes no existing row.** *Apply the rules* (`/rules/apply`) counts what would change in batches without writing; the
  confirmation carries a fingerprint of the ordered rules and writes nothing if they changed since the preview. Deleting a rule leaves the
  rows it set without a category, it does not quietly run the other rules: every change of existing rows goes through the preview.
- **Archive, delete, merge**: archiving is refused while a rule sets the category; a category in use (by a rule, a hand choice or a rule
  result) cannot be deleted; merging moves the rules, hand choices and rule results to another category of the same scope (or of both scopes)
  and then removes the merged one, in one short transaction, so nothing in use is ever deleted.
- **A pending bank row with a hand-set category is kept** (marked no longer reported) like one with a note; one with only a rule result is
  deleted as before, its rule columns going with it.
- **Index**: the filter's per-row lookup of the hand choice uses the primary key of `transaction_category`, so a category filter together
  with a date filter still runs on the date index without a temporary sort (`TransactionSearchTest`).
- **Logging**: counts and exception classes only; no rule text, IBAN, category name or amount.

## Left for later

#143 (re-run rules when a checked row changes), #144 (choose "no category" by hand), #145 (categorise right after a restore); the review inbox
(#92), transfers (#96), splits (#99), export of the category (#103), totals per category over time (M4).

## Contracts

The migration `V15__categories.sql` only adds; no merged migration, the backup format, the release assets, the health endpoint, the
configuration property names or the layout of the data folder changed. `TransactionFilter` gained one component and keeps its old constructor;
`BankSyncService` and `CsvImportService` take one more constructor argument (the category service).
