# 520: totals per person on the Advances page

Part of the M8 bundle #641.

- **`AdvanceService.totalsPerPerson`** is the one place that adds the open rests per person (as `totalOwed` is for the overall total), so the figures
  of the persons always add up to the total owed. The page (`AdvanceViews.page`) only formats them; a view adds nothing.
- **Who is one person**: the name read ignoring case and the spaces around it (`robin example` and `Robin Example` are one). The names are free text the
  owner typed in splits and there is no list of people; the spelling of the oldest open advance is shown. Nothing is stored or renamed.
- **Order**: the largest total first; equal totals keep the order of the oldest advance (the order the open list already uses).
- **Section** *Per person* sits between the headline total (which keeps its age badge: the figures rest on the same rows) and the open list, and only
  when something is open. A person whose advances are all paid back is not in it; they are in the folded list of repaid advances as before.
- The count of open advances per person is shown beside the amount.
