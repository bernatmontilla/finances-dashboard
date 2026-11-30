# 92: the review inbox, and remembering a correction as a rule

## What was decided

- **What is in the inbox.** A row is in it when it is booked, has no hand choice (`transaction_category`), has no rule category
  (`t.rule_category_id is null`) and has no skip mark. One `where` (`TransactionService.REVIEW_INBOX_WHERE`) is the page, the
  overview count and the guard of every write of a remembered rule, so the three can never disagree. Pending rows are left out: a bank
  sync may remove them, and a hand choice would keep them forever as "no longer reported" (decision 88). Order and paging are those of
  `/transactions` (`booking_date desc, id desc`, `PAGE_SIZE`). `TransactionFilter` and its `where` are untouched.
- **"Leave uncategorised" is an inbox mark only** (`transaction_review_skip`, V16, written only by `CategoryService`). The row has no
  category and is not in the inbox. It does not stop *Apply the rules* or `categoriseNew`: a later rule may still give it a category, and that
  shows in the apply preview. The stronger "no category by hand, over every rule" is #144. `skip` is refused (reason `NOT_SKIPPABLE`) for a
  pending row or one that already has a category; `setHand` deletes the mark in the same transaction; *Put back* (`unskip`) is on the
  transaction's page. A skip mark never blocks a delete: only booked rows get one, and only the bank sync deletes (pending rows).
- **One tap from the list** means a `<select>` and *Set* on the row, without opening the transaction (templates hold no script). It goes through
  `CategoryService.setHand`, so the existing checks (archived, scope) give the error on the inbox page. The page then redirects to
  `/review?page=N&offer=<id>#offer`.
- **The offer** (`RuleOffer`, pure): the row's IBAN when it has one that passes `AccountService.isValidIban` (an equal IBAN cannot be broader than
  the row it came from), else the whole clean counterparty; the source's direction; the hand-chosen category, shown and not editable. No
  description words, account or scope. No offer when the row has neither a counterparty nor a usable IBAN, or no hand choice.
- **Breadth guard** (`CategoryService.checkOffered`, shared by *Count again* and *Remember*): refused with nothing stored when neither
  counterparty nor IBAN is set; when there is no IBAN and fewer than 3 letters are left after folding and removing the generic words
  (`RuleOffer.GENERIC_WORDS`, read from `src/main/resources/rule-generic-words.txt`: generic words only, never a company name, hard rule 1; kept as data because `GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` rejects any string literal in the main code that contains that word); and when the rule does not match the source transaction.
  The offer also lists up to 5 distinct other counterparties it would catch, so an over-broad text shows before it is saved.
- **"Would also catch N"** counts the inbox rows with clean fields (`clean_version is not null`), other than the source, that
  `RuleMatcher.matches` accepts, in batches of `BATCH_SIZE` outside a write transaction. *Count again* (`action=check`) recounts edited values and
  writes nothing; its button comes first in the form so that Enter in a field never saves.
- **Saving writes the rule and the catch.** `addRule` (last in position, as today), then each inbox row the new rule matches gets
  `RuleMatcher.firstMatch` over all current rules (what *Apply the rules* would give it), in batches each in its own short transaction whose first
  statement is a write. Every update repeats `REVIEW_INBOX_WHERE`, so a row the owner set by hand or left out between the count and the write is
  left alone, and so is any row with a hand choice (the source included: it keeps its hand choice and gets no rule columns).
  **This narrows decision 88** ("a changed rule changes no existing row") only for rows that have no category at all: the offer's count is the
  preview, nothing the owner can see is replaced and no other row changes. Rows the rules have not looked at yet (`rules_checked = 0`) are
  written too, with `rules_checked = 1`: that is exactly what `categoriseNew` would write for them (it now sees the new rule), so the count shown
  and the rows caught agree whether or not a pass ran first.
- **The offer form of a transaction's page posts to the same `POST /review/rule`.** *Count again* and any refusal are rendered by the inbox page
  (the offer names its source transaction), and *Remember* redirects to `/review?page=N&caught=K#caught`, which says how many were caught. One code
  path instead of a second renderer for the transaction page.
- **Overview**: a notice `overview.reviewInbox(N)` linking to `/review` when N > 0, beside the fixed-costs notice. A count of rows, no figure from
  a source, so no age. No navigation entry (the nav stays at seven links for 360 px): the inbox is reached from that notice, from the
  categories page and from the transactions page when its "No category" filter is on.
- **Phone**: rows are stacked, not a table; select and *Set* share one line; every control in the inbox and the offer is at least 2.75 rem (44 px).
- **Errors**: `NOT_FOUND` is a 404; `NOT_SKIPPABLE` is a 400; every other refusal is shown on the page with its message key.
- **Logging**: counts only (`Remembered a category rule: N other transactions caught`); no counterparty, IBAN, rule text, category name or amount.

## Left out

Categorising several rows of one counterparty at once without a rule (#147); "no category" as a hand choice that beats every rule (#144); re-running
rules when a checked row changes (#143); categorising after a restore (#145); repairing cut-off names (#113). Splits, transfers and budgets.

## Contracts

Migration `V16__review_inbox.sql` only adds a table; merged migrations are untouched and an older backup restores (it has no skip marks).
The configuration, the data folder, the backup format and the release assets are unchanged. `SettingsBackupPagesTest` and `BackupServiceTest`
state the database version (15 becomes 16): that follows from the added migration.
