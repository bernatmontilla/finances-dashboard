# 762: the income add form returns to the proposals page

#748 left this open ([748-income-proposals-page.md](748-income-proposals-page.md) names it); #749 did the same for the fixed cost forms ([749-fixed-cost-forms-return.md](749-fixed-cost-forms-return.md)).

*Add as income source* on `/income/proposals` now links with `from=proposals`, next to the `from=todo` that #743 added for the To do tab. The add form keeps it in a hidden field, through a refusal too, and the back link, *Cancel* and a successful *Save* go to `/income/proposals`, so the owner can work through the proposals in a row. The new source is one click away through the proposals page's back link.

- Only the two words `todo` and `proposals` are recognised; any other value is ignored, so the redirect is always one of three fixed paths (no open redirect).
- `from` only affects the add form; the edit form still returns to `/income`.
- Left out, filed as #814 (going to `/income` after the last open proposal) and #815 (returning to the month page).

No route, figure, message key or stored data changed.
