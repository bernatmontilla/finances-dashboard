# #136 Search by counterparty IBAN, several accounts at once

Part of the M7 bundle #548. Left out of #84.

- **IBAN search.** The search phrase is also looked for in the counterparty IBAN (delivered and clean)
  when, with spaces taken out, it reads as the start of an IBAN: at least four characters, two
  letters and two digits first (`TransactionFilter.ibanPhrase()`). Any other phrase never reaches
  the IBAN column, so "nl" or a word does not list every Dutch counterparty. Case and spaces do not
  matter. The match is "contains", so a part of an IBAN after the country and check digits works.
  No new column, no index: the search already scans the filtered rows.
- **Several accounts.** The *Account* select became a group of boxes with one name, `account`; a
  repeated parameter reaches the server as `account=1,2`, and that is also what the links carry.
  One id is `TransactionFilter.accountId` as before (the query plans are unchanged), two or more are
  the new `accountIds`; a row of any of them matches, still combined with the other filters by AND.
  Nothing ticked means all accounts, as before. The export keeps the same filter through its hidden
  `account` field. An address with `account=7` still works.
- Existing assertion changed on purpose (spec change): `TransactionsPagesTest` no longer expects
  `id="account"` on a select, it expects the boxes.
