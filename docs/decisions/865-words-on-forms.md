# 865: product words explained on the forms, and what was left of #871

Issues: #865 (rule 6, a product word is explained the first time) and the last points of #871 (large text on a phone).

## Words on forms

- **Under the field, not behind a "?".** A help fold is never inside a form (#847), so a word that is a field is explained by the hint line
  under it (`choices(..., hintKey)`), which a screen reader reads with the field. *Scope* now says whose money it is, on every form that asks for it.
- **What the thing is** (a reservation, a fixed cost, an income source) is one line under the title.
- /transfers/own-ibans/1/edit explains the IBAN with a "?" above the form; /rules/clear-limits says in plain words why its rules never match, and folds the rest.
- **One hint was wrong.** The fixed cost form still said that nothing is matched against transactions. A fixed cost with a name or an IBAN has been
  matched for a long time; the hint now says so, and what to do without one.
- /income and the monthly review said "↓ -€50.00 below what was expected", which says *less* twice. The arrow and the word stay, the amount has no minus any more.

## Large text (#871)

- **A long choice in a list box** goes on on a next line instead of being cut at the edge (`field-sizing: content`), below 43.75rem. An ellipsis was not
  an option (#109). A browser without `field-sizing` keeps one line. The two filters above the transactions stay one line at normal text, because the
  chosen account is repeated in full right below them; with large text they stand under each other.
- **The list on /review** puts the amount under the name at large text, as the transactions list does.
- **A minus sign stays with its amount** in a sentence: `Money.inText()` puts a word joiner (U+2060) after it. Used where a balance can be negative inside a
  sentence that wraps: the warning on Today, the sentences on /forecast and the line under a chart. In the tables under a chart the date and
  its amounts stand under each other at large text, each with the word of its column, so an amount stays whole there too (scrolling sideways cut an amount without a sign of it).

## Changed assertions

`IncomePagesTest` (twice) expected the double "less" described above; `HeadlinePagesTest` and `ForecastPagesTest` (once each) now read the word joiner after the minus in the line under a chart.
