# Planning round 5 (M7): the owner's answers

Round 5 plans M7 from the open issues; the owner had not yet tried M3 to M6 on a running
installation, so the acceptance check of M6 adds to M7 or M8 later.

## Shape

- **One big M7** with every lane at once: finish M6 everywhere (every page in the new style, the
  wrong numbers, the notification and inbox gaps), faster daily use, wealth deeper, the business
  side, and CI and tooling. `Parallel: 6`.
- **Business fixed costs from the bookkeeping tool (#175)**: in M7, as a third source contract
  (`docs/contracts/business-fixed-costs-source.md`) built against a fake server, the same way
  private expenses was; real use waits for the endpoint on the bookkeeping side. They are **shown
  only**: among the business fixed costs and in *Still to come*, with their age, and never subtracted
  from *Business available*, because the after-tax amount from the same tool already counts them.
- **One pull request per lane area** (the owner, later on 2026-12-04, to have as few pull
  requests as possible): the 115 rows not yet started became 13 bundle issues (#544 to #556), each
  one pull request with one commit and one `Fixes` line per part, so each part can still be
  reverted alone. The cost, accepted: each review covers more code, one blocked part holds its
  bundle back, and a bundle's parts are built one after another. The seven rows already building
  keep their own pull requests.
- M7's rows run beside the last rows of plan #323; those that touch the same pages wait for #316
  and #347. #317 (the accessibility pass) stays in M6 and runs before M7's restyles, which keep its
  rules.
- PRODUCT.md gains: business fixed costs (shown only), the forecast's average for categories
  without a budget (#207), and two notifications (a budget near its limit, *Business available*
  low). AGENTS.md lists the third source contract and its host.

## Decisions on open issues

The owner accepted every recommendation below on 2026-12-04.

1. **Settings in the menu (#353, #405, #391)**: yes. The menu shows the Settings sections as an
   expandable group on a laptop and under *More* on a phone, as PRODUCT's *Menu* lists them.
2. **Stale budgets sentence (#408)**: the *Stale* mark goes on the overview's "on track" sentence
   itself, same wording: one rule for stale everywhere.
3. **Fixed-cost matching at start-up (#378, #166)**: yes, once at start-up and in the daily run even
   without a sync, so a command-line restore or a new day catches up.
4. **Checks after *Sync now* (#413, #460)**: the data-problem and the fixed-cost and goal checks run
   after *Sync now* too, not at start-up. Messages stay once per episode.
5. **Budget near its limit (#438)**: yes, with the overview's existing *near* rule, its own switch,
   once per budget per month.
6. **Needs you card (#379)**: adds a stale after-tax or private-expenses source and splits that
   need review (#154); the notification log stays in Settings.
7. **Hidden rule columns (#350, #351, #352)**: #351 yes (usage, *set by* and the delete guard count
   only what shows, with #151); #352 yes (Apply refreshes hidden columns, the preview counts only
   visible changes); #350 no (removing a split brings back what was there, decision 99).
8. **Account scope change (#358, #359)**: changed by the owner on 2026-12-04, when the worker on #358
   showed that a choice of the old scope would keep counting in the new scope (a wrong number):
   a scope change is **refused** while hand choices or split parts of the old scope remain on the
   account (transfer rows do not count), like the other refusals of an account edit. #515 had
   already built the earlier warning; #531 turns it into the refusal. Rules of the old scope
   (#359) are flagged on the rules page.
9. **Fixed cost's category on matched rows (#389)**: no new mechanism; the fixed-cost page offers
   "make a rule from this fixed cost", so rules stay the one way categories are set.
10. **First due date of a confirmed proposal (#182)**: the proposal's oldest charge, so the
    back-fill links the whole run.
11. **Investment extras**: total put in since the newest values (#334) and gain per scope (#332)
    yes; gain over time as a chart (#333) after #452; a yearly return (#335) no, it is easy to
    misread without share prices.
12. **Archive date (#328)**: yes, from now on; accounts archived before stay as today, no date
    guessed.
13. **Balance after each CSV row (#266)**: yes, only when the file has a balance column, never over
    a typed balance and never twice on re-import.
14. **Investment deposits from transactions (#279)**: proposed flows the owner confirms, each
    linked to its transaction, so a hand flow and a derived one never count the same money twice.
15. **Unbudgeted spending in the forecast (#207)**: yes, the average of the last full months,
    leaving out fixed-cost-matched rows and transfers.
16. **Business warnings (#439)**: only "Business available below zero or a threshold".
17. **Business runway (#292)**: as the issue suggests: payments counted are incoming private rows
    from an own business-scope account; the numerator is *Business available*.
18. **Business budgets (#196)**: no. Budgets stay on private categories.
19. **PRs with 3000 or more changed files (#473)**: build the hold; such a PR counts as risky in
    auto-merge and in the review's skip step.
20. **`finances/settings/**` as a risky path (#366)**: yes.
21. **Library logs in page tests (#326)**: yes, recognise the test's own request threads.
22. **Close the issues triage marked done or drop**, each with a one-line reason; any can be
    reopened from it. Done: #398, #432, #361 (after the rows that cover them merge), #169, #341,
    #278, #176, #226. Duplicates: #390, #409, #405, #166, #372, #430. Drop: #197, #198, #200, #457,
    #466, #415, #380, #386, #331, #339, #364, #367, #368, #446, #275, #141, #185, #165, #257, #157,
    #158, #161, #138, #223, #220, #270, #241, #240, #251, #233, #232, #215, #216, #44, #190.

Open: #427 (the labels workflow never starts) needs the startup error from the run's page on
GitHub; the REST API does not return it.
