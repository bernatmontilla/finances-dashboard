# Roadmap

Milestones in order. Each is a slice that can be used end to end, not a layer. Only the next one
is planned in detail (its issues and its plan issue); later ones stay one line until their turn.
Written and changed in a planning round (skill `plan-product`).

## Done

Accepted by the owner on 2026-11-30, on a running installation with one linked bank account.
`[x]` was checked by hand; `[ ]` was not tried and is accepted on its tests, to be reported as an
issue if it fails in use.

### M0: walking skeleton (plan #13)
An installable, self-updating jar that serves the overview page.
- [x] The build passes and CI is green; every merge with a release label produces a release.
- [x] The service runs from `docs/install.md`, bound to localhost, with a memory cap.
- [x] The overview opens at phone and laptop width.
- [x] The update timer runs nightly and the installed version is the newest release.
- [ ] An actual self-update to a newer release (proven by the next release).
- [ ] An update that fails halfway leaves the old version running (covered by the tests of `update.sh`).

### M1: accounts (plan #14)
Linked bank accounts, manual accounts and CSV import, every balance with its age, backup and restore.
- [x] A bank linked through Enable Banking shows its account, balance and transactions.
- [x] *Sync now* twice in a row adds nothing twice.
- [x] Every balance shows its age.
- [x] The service log holds no IBAN, token or key.
- [ ] Manual accounts, CSV import, backup and restore, stale with the network off, consent expiry.

### M2: free to spend (plan #23)
The after-tax source, the two headline numbers with their build-up, reservations and fixed costs.
- [x] The after-tax source is fetched nightly and on demand; its held-back lines add up.
- [x] *Private free to spend* and *Business available* side by side, each with its age, never summed.
- [x] Repeating payments are proposed as fixed costs.
- [ ] Reservations, confirmed and matched fixed costs, price-change and missing flags.

What the acceptance check found, and what M3 does with it:
- Card payments arrive without a counterparty; the merchant is inside the description. Transfers
  repeat labelled IBAN, BIC and name fields in the description. Some names are cut off. → M3 starts
  with clean counterparties and descriptions (#81).
- The pages are hard to read at a glance: plain-link navigation, the version above the headline
  numbers, a balance-age sentence that is too long. → design pass (#78).
- Two fixed-cost proposals for the same counterparty cannot be told apart. → #74.
- Few fixed costs were proposed. That matches the one account linked so far: the others are on
  accounts not yet added, or business costs that live in the bookkeeping tool.

## M3: where it goes
**Delivers**: a readable dashboard, clean counterparties and descriptions, a searchable transactions
page with notes, categories set by local rules, a review inbox, transfers between own accounts,
splits and CSV export.

Acceptance:
- [ ] Every page has the same navigation and reads well on a phone, light and dark.
- [ ] Card payments show the merchant as counterparty; descriptions show the useful text, and the
      bank's raw text is still reachable.
- [ ] Searching a counterparty and filtering a month and an account finds the right transactions,
      with their sums; a note on a transaction survives a sync.
- [ ] Rules set categories on new and existing transactions; each transaction shows which rule set
      it; a category set by hand is never overwritten.
- [ ] Correcting a category in the review inbox offers a rule, and the inbox shrinks after a few
      corrections.
- [ ] Money moved between two own accounts counts as neither spending nor income.
- [ ] A payment split over three categories adds up to the cent.
- [ ] An export opens in a spreadsheet and its amounts match the transactions page.
- [ ] Categories, rules, notes, splits and transfer pairings survive a backup and restore.

Plan issue: #106 (#108 to #114 added in round 3: pieces intake split off #78 and #81)

## M4: steering
**Delivers**: private expenses paid from the business account, income sources, monthly budgets,
the monthly and yearly review, and a forecast.

Planned in round 3 together with M5, before M3 was accepted, so the work runs without a pause. The
issues are rough requests: intake specs each one against the code when its turn comes.

Acceptance:
- [ ] Private expenses from the bookkeeping tool appear as transactions, can be categorised, and
      count as private spending without changing a headline number. They go stale with the source,
      and an answer that would remove all or many of them waits for the owner's confirmation.
- [ ] The monthly subsidy and allowance are proposed as income sources; an irregular one takes an
      expected amount per month; each month shows expected against received.
- [ ] A budget on a category shows spent, left and on-track during the month, with fixed costs
      already committed; the overview shows budgets near or over their limit.
- [ ] The monthly review adds up from the transactions page, and says when a month's data is
      incomplete.
- [ ] The yearly review shows each month and each category for the year.
- [ ] The forecast shows the lowest expected private balance in the next three months, and the
      overview warns when it goes below zero.

Plan issue: #128 (starts after the last M3 row)

## M5: wealth
**Delivers**: balance history with charts, net worth, investments with the amount put in, debts with
interest and a student-loan kind, savings goals and runway.

Acceptance:
- [ ] Every account shows its balance over time; the wealth page shows net worth over time.
- [ ] An investment account shows value, amount put in and gain or loss.
- [ ] A student loan with a rate change and a pause shows interest per year and a payoff date that
      match a hand calculation.
- [ ] Two goals sharing one savings account each show their progress and the monthly amount needed.
- [ ] Runway shows how many months private savings cover average spending.


Plan issue: #129. Round 4 added #265 (the wealth page with net worth, which the acceptance above
asks for) and #281, #285, #289, #293 (the figures that go on it).

## M6: simple and clear
**Delivers**: a dashboard that looks simple on a phone and uses the whole screen on a laptop, a
menu that reaches every page, colours that always mean the same, an inbox that only asks about
recent rows and suggests the category, notifications through ntfy, and money advanced for others.
Also the seven open correctness bugs, because a wrong number beats everything.

After this I can open the dashboard on a laptop and see at a glance what is free to spend and what
needs me, sort this month's transactions in a few taps, and get a message on my phone when
something needs me, without reading paragraphs.

Planned in round 4. The design rules are in `PRODUCT.md`, section *Look and use*.

Acceptance:
- [ ] On a laptop every page fills the screen with the menu on the left; on a phone there is a
      bottom bar. Every page except forms and detail pages is in the menu.
- [ ] The overview reads at a glance: the headline numbers, what needs me, still to come,
      budgets and net worth as cards; every figure has an age badge, and the details are one tap away.
- [ ] Colours mean the same on every page, in light and dark; the switch in Settings overrides the
      system; nothing is told by colour alone.
- [ ] With the keyboard only I can reach every page and categorise a row; focus is always visible.
- [ ] The inbox only shows rows from the inbox start date; moving the date changes it; older rows
      show as *not categorised* in the monthly review.
- [ ] An inbox row shows the suggested category and one tap accepts it; the history clean-up
      categorises all old rows of one counterparty at once.
- [ ] The test notification arrives on my phone; a passed budget sends one message without an
      amount and does not repeat the next day; the weekly digest arrives.
- [ ] Part of a split marked as advanced for someone does not count as my spending, shows in a list
      of open advances, and is settled when the money comes back.
- [ ] Every page still works with the script switched off in the browser.

Plan issue: #323 (starts after the last M5 rows)

## M7: everything in place
**Delivers**: every page in the new style with the Settings sections in the menu; the known wrong
numbers fixed (a fixed cost between two counted accounts in the forecast, an account's scope
change, fixed-cost links after a change and at start-up); notifications after *Sync now*, a budget
near its limit, a goal past its date, a business warning and a steadier digest; faster daily use
(sortable tables, filters without a reload, the inbox by keyboard, history clean-up in groups with
undo, fixed-cost and income-source proposals); wealth deeper (balances and investment values from
CSV, investment and debt flows from transactions, gain per scope, debt interest still to pay,
runway with investments, archive dates in past net worth); the business side (business runway,
*Business available* over time, business fixed costs from the bookkeeping tool, shown only); a
complete data export; and a CI review that holds every risky pull request.

After this I can use every page the same way on a phone and a laptop, trust that the forecast,
reviews and wealth figures match my own sums, keep the inbox and old history tidy in a few minutes
a week, and see the business side as clearly as the private one.

Planned in round 5 as one milestone with five lanes; the answers are in
`docs/decisions/plan-round-5.md`.

Acceptance:
- [ ] Every page, Settings and the forms included, is in the new style; the Settings sections are
      in the menu.
- [ ] A fixed cost that moves money between two of my counted accounts no longer lowers the
      forecast, and the forecast includes my average spending in categories without a budget.
- [ ] Changing an account's scope warns me about choices and rules of the old scope and changes
      nothing I entered.
- [ ] After *Sync now* a data problem or a missing fixed cost notifies me without waiting for the
      night; a budget near its limit notifies me once that month.
- [ ] Transactions and fixed costs sort by any column; the transactions filter applies without a
      reload; I can work through the inbox with the keyboard only.
- [ ] In the history clean-up I can pick several groups at once and undo a whole group.
- [ ] A CSV with a balance column fills the balance history; investment values come from a CSV;
      a transfer to an investment account is proposed as a deposit.
- [ ] The wealth pages show gain per scope, debt interest still to pay and runway with
      investments; an account archived from now on still counts in past net worth.
- [ ] The business build-up shows *Business available* over time and the business runway; business
      fixed costs from a fake bookkeeping server show with their age and do not change *Business
      available*.
- [ ] The data export holds the own IBANs and the "no category" marks; an older backup still
      restores.
- [ ] A pull request touching a risky path always gets the full review.

Plan issue: #478 (built; waits for the acceptance check).

## M8: loose ends
**Delivers**: the open follow-ups of M3 to M7, wrong numbers first: own IBAN changes that move a row
to the other scope, the forecast's double-counted and missed fixed costs, fixed-cost links after an
end date; *Yours in total* below the headline numbers and *Private free to spend* over time; every
form and list in the new style; checks and the daily run that catch up without a sync; sorting and
filters on the transactions page; advances written off and larger repayments; income proposals that
are counted and irregular ones proposed; a complete data export; debt suggestions that can be asked
again; balance and investment values from CSV; investment deposits from transactions; source address
changes for every source; and a demo that shows the bank link flow.

After this I can see what is mine in total without adding it up myself, trust that the forecast and
the transfers match my own sums, and find nothing half finished on any page.

Planned in round 6; the choices are in `docs/decisions/plan-round-6.md`.

Acceptance:
- [ ] Below the headline numbers, folded, *Yours in total* adds them up, with the older age, and is
      stale when either is; the private build-up shows *Private free to spend* over time.
- [ ] Removing an own IBAN entry or changing its scope never leaves a row counted under a category
      of the other scope.
- [ ] The forecast counts a booked fixed-cost payment once, counts a fixed cost paid into a counted
      account as money coming in, and says when it left a transfer out or when its averaged months
      may be incomplete.
- [ ] Every form and list, the review inbox, build-up and import pages included, is in the new style.
- [ ] After *Sync now* a money warning arrives without waiting for the night; with sync switched off
      the daily run still matches fixed costs.
- [ ] Transactions sort by category, account or description; the account page sorts too; *Choose
      several rows* can tick the whole page.
- [ ] An advance can be written off, and a repayment larger than the advances is linked with the
      rest counted as income.
- [ ] An irregular income is proposed with an expected amount; open income proposals count on the
      overview.
- [ ] The data export holds the income proposals and the business fixed costs from the tool; an
      older backup still restores.
- [ ] A dismissed debt suggestion can be asked again; the wealth page names the assumed debt months.
- [ ] A CSV of investment values fills the value history; a later file completes a part-day
      balance; a removed imported day does not come back.
- [ ] A transfer to an investment account is proposed as a deposit.
- [ ] Changing the address of the private-expenses or business-fixed-costs source asks *Same source*
      or *Remove the old history*, and keeps everything I entered.
- [ ] `scripts/dev/demo.sh --keep` keeps its folder; the demo walks the bank link flow to the callback.

Plan issue: #647 (built; waits for the acceptance check).

## M9: honest and finished
**Delivers**: the follow-ups M8 left behind, wrong or missing facts first: an expired bank consent in
*Needs you* with *Renew*, the right *latest delivery* line on the overview, no empty forecast section,
the reserved amount on the *Private free to spend* history; field errors next to the field on every
form and Settings fetch lists that fit a phone; income proposals that leave refunds out and *Other
income* as a filter on the transactions page; a *Transfer* mark on the fixed costs list; and a fetch
that starts as soon as I answer a source address change.

After this I can trust every age line on the overview, see at once why a figure is stale, and fix a
refused form without hunting for the field.

Planned in round 7; the choices are in `docs/decisions/plan-round-7.md`.

Acceptance:
- [ ] With an expired bank consent, *Needs you* says so and *Renew* starts the bank link.
- [ ] On the demo overview, *the latest delivery* shows the real age of the transactions.
- [ ] A fresh installation's forecast shows no empty *What this estimate assumed*.
- [ ] The private build-up draws the reserved amount, like the business one.
- [ ] A refused form names the field and puts the error next to it; the top box links to it.
- [ ] At 360 px a failed fetch in Settings does not overlap its neighbours.
- [ ] A categorised or split incoming row is never proposed as income; confirmed income sources are
      unchanged.
- [ ] The transactions page filters by *Other income*, and the reviews link to it.
- [ ] The fixed costs list marks a fixed cost I marked as a transfer.
- [ ] Answering *Same source* or *Another source* starts a fetch at once.

Plan issue: #697 (built; waits for the acceptance check).

## M10: every page reads right
**Delivers**: the follow-ups M9 left behind: the age line of fixed costs, budgets and income no longer
waits for accounts that never receive transactions; no empty *What this estimate assumed* on the
runway; a fixed costs list that reads at phone width; a refusal on the account page shown where I
look; and every history caption describing the line the chart is about.

After this no page says something is missing when it is not, or hides that it did not save.

Planned in round 8; the choices are in `docs/decisions/plan-round-8.md`.

Acceptance:
- [ ] With a manual debt account that only has typed balances, *Fixed costs still to come*, *Budgets*
      and income show the age of the real deliveries, not *No transactions delivered yet*.
- [ ] /runway without a private savings account shows no empty *What this estimate assumed*.
- [ ] At 360 px a fixed cost paid by a transaction reads normally on the fixed costs list.
- [ ] A refused balance on a manual account's page is said at the top, and its form is open.
- [ ] Every history caption's *lowest* and *highest* describe the solid line.

Plan issue: #714.

## M11: clear at a glance
**Delivers**: the same dashboard, made easy to read and use: a new look with one big number and a
clear order on every page, a menu of seven entries, one *To do* page for everything that needs me
with categorising one transaction at a time, lists that read as tables, Plan pages that put
decisions first, one pattern for every form, shorter Wealth, Reports and Settings pages in plain
words, and an accessibility and reading check of every page. Nothing it can do is removed and no
figure changes.

After this I open the dashboard and know within seconds what I can spend, what needs me and where
to tap; and I can do all of it by keyboard or with a screen reader.

Planned in round 9; the choices are in `docs/decisions/plan-round-9.md`, the design in
`docs/product/DESIGN.md` with pictures in `docs/product/design/`.

Acceptance:
- [ ] Every page has the new colours and type, in light and dark; no page looks like the old one.
- [ ] The menu has seven entries; a group's pages are tabs; I reach every page in at most two taps
      and always see where I am.
- [ ] On my phone, *Today* shows free to spend and what needs me without scrolling; an out-of-date
      figure says so once, with why and how to fix it.
- [ ] In *To do* I categorise ten rows with one tap or one key each without scrolling, and I can
      still do it as a list.
- [ ] At 360 px a transaction reads in at most three lines; the account page opens on its balance.
- [ ] On the fixed costs page I answer a missing charge and a changed price with one tap each; every
      other action is on the fixed cost's own page.
- [ ] Any two forms look like the same app; help is a sentence under the field.
- [ ] Wealth, Runway and the reviews show their figure and chart in the first screen; no page has a
      paragraph above its first figure.
- [ ] No Settings page is longer than two screens on a laptop.
- [ ] With the keyboard only, and with a screen reader, I can read *Today*, categorise a row and add
      a fixed cost; text at 200% loses nothing; every page still works with the script switched off.
- [ ] Everything I could do before M11 I can still do, and every figure is the same as before.

Plan issue: #732 (starts when the owner adds its `plan` label).

## Later
- What the acceptance checks of M3 to M11 turn up.
- Left open in rounds 6 and 7: the calculated debt balance in net worth and the payoff (#558, #559),
  debt payments linked without a confirm (#562), a fixed cost's schedule history (#483), an index
  for the sorts (#490), notes on the tool's business fixed costs (#495), a rule on the hint alone
  (#588), extra names per account (#610), matching the tool's business fixed costs with my own
  (#493), one payer's repeating and irregular income (#678), expected amounts for later months
  (#676), the receiving own account of a transfer fixed cost (#663), the window for investment
  flows (#690).
