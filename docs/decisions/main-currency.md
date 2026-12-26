# One currency per installation, chosen before the first amount

The owner asked for the app to work for people who do not use the euro.

- **One currency for the whole installation**, under *Settings, Appearance*. Not an account in dollars next to one in euro: adding those up needs an
  exchange rate for every day, which means asking another host for it (hard rule 7) and figures that change while no money moved. Everything
  the app shows is a sum over accounts, so mixed currencies would touch every page. It can still be added later; nothing here is in the way.
- **It can change only while no amount is stored.** Nothing is converted, so changing it later would turn 100 euro into 100 dollar on every page.
  A warning limit and the daily figures behind the charts count as amounts too
  (`RegionalServiceTest` finds a new `_cents` column that is not looked at). An account without a balance does not count, so a wrong first choice can be put right. On an installation without accounts, *Today* says which
  currency it is with a link to change it. Existing installations stay in euro.
- **Only currencies with two decimals** that a country uses today (Java's own list): an amount is whole hundredths in the database, the contracts and the
  export. The yen and the Kuwaiti dinar are left out for that reason.
- **A country can leave its currency.** The list to choose from follows Java's, but an installation keeps the currency it has: a stored code only has to be a
  real currency with two decimals. Otherwise a Java update could turn every stored amount into euro.
- **Where it lives.** The column `appearance.currency`, read by `RegionalService` and handed to `finances.money.Regional`, a static value: an
  installation has one, and passing it through every calculation would touch about 190 places for a value that never differs between them. It is
  read again before every page and right after a restore, because a restore swaps the database file. `Money` refuses any other currency, as it did before.
- **The database refuses a mix.** Every table with a currency had `check (currency = 'EUR')`. The column is made again without it (SQLite cannot change
  a check; every value was `EUR`, so nothing is lost) and two triggers per table refuse a row in another currency than the installation's. The
  column's default is still `EUR`, so an insert must name the currency (`CurrencyGuardTest`), and a new table with a currency needs the triggers and
  a line in `RegionalService.HOLDERS` (`RegionalServiceTest`).
- **From outside**: a bank account in another currency is listed as not supported and not read, as before. The three bookkeeping contracts expect the
  installation's currency in `currency`; for an installation in euro nothing changes. A CSV file names no currency: its amounts are taken to be in the
  installation's.
- **Left as they are**: the fixed floors in the rules (*less than 10.00 above the usual week is not worth a word*) are the same number in every currency,
  so with a currency of small units, such as the Hungarian forint, some messages come sooner. The property `finances.forecast.warn-below-euros` keeps
  its name, because an installation may have set it; it is in the installation's currency.
- **Long amounts.** `HUF 1,234,567.89` is twice as long as `€1,234.56`, so the big figure of a card gets a smaller size by its length
  (`RegionalText.fit`), the same at every width. An amount in euro up to `-€9,999.99` or `€99,999.99` looks as it did.
