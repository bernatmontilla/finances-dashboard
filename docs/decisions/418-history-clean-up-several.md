# 418: history clean-up, several groups at once and ticked rows inside a group

## What and why

On `/history-cleanup` the owner can tick several counterparty groups and give them one category in one step, and open one group to untick
exceptions and give the rest one category. Both are hand choices as in #311: no rule is made, none is offered (a rule for several
counterparties, or for a group with exceptions, would be wrong; same reasoning as #147 and #260).

## Decisions

- **Several groups without nested forms.** Each card has `<input type="checkbox" form="several" name="group" value="<scope>:<key>">` inside a
  label of at least 44 px with an accessible name that includes the group's name; one `<form id="several">` after the list holds the sort,
  page, one select of every active category and one button. No script. The controller splits at the first colon; a value without one or with
  an unknown scope is a 400, a blank key a 404.
- **Write for several groups** (`setHandForOlderGroups`): all checks first (category exists and is active; at least one and at most
  `PAGE_SIZE` groups; blank key; the category must fit the scope of **every** chosen group), then one transaction in which each group runs the
  same `insert ... select` over the group's old-row where as `setHandForOlderGroup` (now one private helper). A group dealt with in the meantime
  adds 0. Count only in the log.
- **Row page** (`/history-cleanup/group/{id}`): `{id}` is any row of the group (the card links its newest). The group is that row's scope and
  `OLDER_KEY`, read in SQL. Lists the group's rows still in `OLDER_ROWS`, newest first, at most `PAGE_SIZE`, all ticked; says so when there are
  more; empty group says it was dealt with. An unknown row or one without a counterparty is a 404.
- **Write for ticked rows** (`setHandForOlderRows`): one statement `... where t.id in (...) and a.scope = ? and OLDER_KEY = ? and OLDER_ROWS`.
  The posted ids can only narrow the old-row where, never widen it: an unknown id, one of another group, a transfer, one booked on or after the
  start date or already dealt with is not written and not counted (hard rule 10); it is not refused, because a refusal would block the whole
  post over a row the owner dealt with elsewhere. (#147 refuses; there the group is a list the page was built from.) The line in
  `docs/gotchas.md` about group writes says so.
- **After a write** redirect to `/history-cleanup?sort=..&page=..&set=N#set`.
- **Refusals** show the page again with the ticks and the category as posted.

## Left out

*Leave uncategorised* for several groups or for ticked rows; a rule offer after these writes.
