# #222 Clip long description in the header of the transaction split page

Part of the M7 bundle #548. Left out of #109 (clip long raw text).

The description in the header of the split page is not in a list, but it is raw bank text of any
length and it pushes the form down. Decision: clip it like a description in a list (`details.clip`,
two lines, opens to the whole text, `LongText.DESCRIPTION`); a short one is unchanged. Display only.
The page of money paid back (`transaction-payback.html`) has the same header; it is not part of this
issue and was left alone.
