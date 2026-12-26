# Answers are remembered while one page is made

The next step after `faster-pages.md`: Today asked the database 714 questions, 149 different ones, and the number grew with every fixed cost.
Measured on the demo set plus 6,000 invented transactions, on one processor core, after a warm-up, the median of fifteen visits:

| Today | Before | After |
|---|---|---|
| with 6 fixed costs | 0.28 s, 714 statements | 0.20 s, 220 statements |
| with 20 fixed costs | 0.66 s, 3,103 statements | 0.28 s, 498 statements |

- **`VisitMemory`** remembers what was read during one visit (a GET), for the thread that makes the page. The page is gone, the memory is
  gone. So this is not the cache this application does without: a sync, a restore or what the owner enters is on the next page, as before. A
  figure that stands in two places on one page now also comes from one read, where a sync halfway could make them differ. What a sync writes
  while a page is being made may be on that page in part, as before; the moment in which that can happen is now the whole page, not one read.
- **A write switches it off.** A few pages write (the bank sends the browser back to one). `GatedDataSource` sees every statement, and the first that is
  not a plain read ends the memory for the rest of that visit, before it runs. Nobody has to remember to clear anything.
- **Only what is asked often or is slow goes through it**: accounts, one transaction, deliveries, the links and runs of the bank, income rows, the months of
  spending, and of the fixed costs their standing, flags and charges. The question names the service and *every* value the answer depends on. Not what rests on
  a file or on the clock.
- **Spending is kept per month**, because the parts of a page ask for months that overlap: this month, the year up to it, the two years before it. The rows of two years
  are held for as long as the page is made; a caller outside a page still gets them streamed.
- **The payments of all fixed costs come from one read** (`FixedCostService.arrivedPayments`), where each fixed cost went through a year of spending
  itself. That holds outside a page too.
- **Not chosen**: remembering at the level of SQL statements, in the data source. It needs no change in the services, but the answers would still be worked out
  every time, which is half of the work, and it means imitating a large part of JDBC.
