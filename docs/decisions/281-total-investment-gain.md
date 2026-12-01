# 281: total gain or loss of all investment accounts on the wealth page

The wealth page (#265) gets a section `wealth-investments` with the total gain or loss of the investment accounts, built from the
`InvestmentResult` of each account (#124), unchanged.

- **Rules in the money package.** `finances.money.InvestmentTotal` adds up per-account results (pure, `long` cents, `Math.addExact`).
  `NetWorthService` only gathers the facts (flows and newest balance of each counted investment account) and `WealthViews` only formats.
- **Which accounts.** The investment accounts among the lines the wealth page already counts: active, both scopes, never archived.
- **Partial total, with names.** An account counts only when its own gain exists. The others are left out and named with a reason
  (no value yet, nothing put in on or before the day of the value, too large). The page says "over N of M" when any is left out, so the
  total is never taken for all accounts. With none counted the section says there is no total yet and shows no zero.
- **Put in and return.** The total put in is the sum of what each counted account had put in at the day of its own value; the return
  is gain / put in in tenths of a percent, truncated, and is not shown when the put in is zero or less or the calculation overflows.
  A sum that does not fit is "too large", never wrapped.
- **Age (hard rule 9).** The oldest value date of the counted accounts and the stale marks of the counted accounts. A left-out account
  adds neither. Deposits after a value do not count until a newer value is entered, and the page says so.
- No migration, no contract change, nothing stored or logged by a GET.
