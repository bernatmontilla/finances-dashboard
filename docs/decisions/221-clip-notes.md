# #221 Clip long notes on transactions

Part of the M7 bundle #548. Left out of #109 (clip long raw text); same rule, same markup.

A note is the owner's own text, but it may be up to 1000 characters (`TransactionService.MAX_NOTE_LENGTH`),
so in a list it can fill a row. Decision: clip it like a description, at the same length
(`LongText.NOTE`, 70, once runs of spaces are collapsed): two lines, opening to the whole text, in both
lists (the table of `/transactions` and the list of an account). A note of 70 characters or less is
shown as it is. Display only: the stored note is never cut, and the page of the transaction shows it
whole in its field.
