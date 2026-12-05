# #135: accent-insensitive search

**Problem.** SQLite `LIKE` folds the case of ASCII letters only, so "cafe" did not find "Café" and "MÜLLER"
was not found by "müller" (`docs/decisions/84-transactions-search.md`).

**Decision.** A derived column `transactions.search_text` (migration V47, nullable, additive): the delivered
and the clean counterparty and description, folded by `SearchText.fold` (NFKD, marks removed, lower case,
and `ß æ œ ø đ ł ı þ` spelled out), one per line, a repeated text once. The search compares the folded phrase
with it. The phrase and the stored text are folded by the same method, so the two sides always agree. A
phrase that reads as an IBAN is still searched in the IBAN columns as before.

**Why a column and a trigger and not a function.** The folding needs Unicode tables, which SQLite has not,
and a user-defined function would have to be registered on every connection that `GatedDataSource` hands
out. The texts are written in several places (delivery, the clean layer's derive and repair, an older
`clean_version`); a trigger `after update of` the four texts sets `search_text` back to null, so no write
path, present or future, can leave it out of date. `TransactionService.deriveSearchText` fills the nulls in
batches of 500, each a short write transaction bound to the texts it read (a row that changed meanwhile
stays null and is read again), before every search that has a phrase. The next batch continues after the last id
read, so a row that cannot be written never blocks the ones after it. If the derivation fails (a busy database
while a sync writes), the search logs one line without data and finds the rows by their delivered texts. When nothing is missing that is one
read of the partial index `transactions_search_text_todo`. An insert leaves the column null (no insert
statement changed). A row that is still null when the query runs (written in that moment) is found by
the delivered texts in ASCII case, as before.

**Upgrade and backups.** The column starts empty for every existing row and is filled by the first search
(one pass over the table, in short transactions). A backup is the whole database file: an older one
restores, is migrated, and is filled the same way. Nothing the owner entered is read for this or changed by
it; the data export and the transactions CSV do not list the column.

**Behaviour that changes.** A phrase with an accent also finds the unaccented text and the other way round
(that is the request); an ASCII phrase finds what it found, plus accented texts. Letters of other scripts
(Greek, Cyrillic) now match in any case. Not done: matching "ae" with "ä" (a German spelling) or any
transliteration beyond removing marks and the spelled-out letters above.

**Migration number.** V47: V44 to V46 were taken by the pull requests merged before this one (Flyway refuses a
migration numbered below the newest applied one). `MigrationV47Test` starts from a version-46 database.
