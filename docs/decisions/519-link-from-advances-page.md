# 519: link a repayment starting from an advance

Part of bundle #641 (M8). Follow-up of #156 (`docs/decisions/156-advances.md`).

## What was decided

- **Two steps, one form.** An open advance on Plan → Advances gets *Link money paid back*. It opens a picker (`GET /advances/{id}/payback`) that lists
  incoming rows; a pick opens the existing form of that transaction (`/transactions/{id}/payback?advance={id}`) with the advance filled in. The rules
  of linking (sum, limits, refusals) stay in `AdvanceService.link` only; the Advances page writes nothing.
- **Which rows are offered** (`AdvanceService.candidatesFor`): the same conditions as `refusal` (booked, incoming, private, not the bookkeeping account,
  not a transfer, no split, no link on the Income page, not from an own IBAN) plus: booked on or after the advance, and not yet linked to any advance
  (a linked row is edited from its own page). Newest first, at most 50.
- **The prefill** is what the money can pay of this advance (the smaller of its open rest and the incoming amount). The owner can change it and add
  other advances; the amounts must still add up as before.
- An advance that is not open (paid back, or not counted) has no picker: 404.

## Assumptions

- The picker lists rows by date, counterparty, description and amount, without a search box; a row older than the newest 50 is reached from its
  own transaction page, which still links as before.
