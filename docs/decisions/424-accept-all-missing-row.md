# 424: a row gone before confirming shows the confirm page again

**Status:** done. **Issue:** #424. Follow-up of the review of #410 (#310).

## What it does

On *Accept all suggestions*, a pick for a transaction that no longer exists (a restore of an older backup in
between, or a forged id) used to end in a 404. Now the confirm page is built again from the suggestions as they
are now, with `error.review.acceptAll.gone` ("a transaction on this list no longer exists, nothing was saved"),
like every other refusal (`ReviewController.acceptAgain`). If no row on the page has a suggestion any more, the
answer is the redirect to `/review?page=N`, as for the other refusals.

## Decisions

- Refuse everything, never store part of the list: `CategoryService.acceptSuggestions` already stores nothing on
  `NOT_FOUND` (decision 310), so it is unchanged.
- A new message key, not `error.category.not_found` (that one says "category or rule").
- The only `NOT_FOUND` that `acceptSuggestions` throws is for a transaction (an unknown category is
  `UNKNOWN_CATEGORY`), so the controller needs no further check.
- Nothing is logged.
- The existing test assertion `unknown` (404) changed to 200 with the new text: this spec changes that
  behaviour (hard rule 3).

## Left out

The same 404 in `setCounterpartyCategory` (#147): there `NOT_FOUND` also means "the group's source row is gone",
where a 404 is right.
