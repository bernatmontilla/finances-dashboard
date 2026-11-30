# Contract: private-expenses source (version 1)

Private things are sometimes paid from a business account, for example with the company card. The
dashboard does not show business accounts' transactions; the bookkeeping tool does, and it already
knows which payments it booked as private. Any tool can tell the dashboard about them by offering
one endpoint that answers as below. The dashboard knows nothing else about the tool.

The dashboard counts these expenses as private spending: in categories, budgets, the monthly and
yearly review. It does **not** subtract them from any headline number: the money left the business
account, and *Business available* already reflects that through the after-tax source.

This file is a public interface (`AGENTS.md`, hard rule 4): change it only backwards-compatibly,
or add a version 2 next to it.

## Request

```
GET <configured URL>?from=2026-01-01
Authorization: Bearer <configured token>      (left out when no token is configured)
Accept: application/json
```

`from` is a booking date (ISO `YYYY-MM-DD`). The source answers with every private expense booked
on or after it. The dashboard calls it at most once per sync (daily, and when the owner presses
*Sync now*), with a 10 second timeout, and asks for the last 90 days; the first time, and when the
owner asks for it, from as far back as it wants (for example the start of last year).

## Response

`200 OK`, `Content-Type: application/json`:

```json
{
  "contract_version": 1,
  "as_of": "2026-01-15T06:00:00Z",
  "currency": "EUR",
  "from": "2026-01-01",
  "expenses": [
    {
      "id": "exp-2026-0042",
      "booking_date": "2026-01-03",
      "amount_cents": 1234,
      "counterparty": "Corner Grocery",
      "description": "Groceries",
      "category_hint": "groceries"
    }
  ]
}
```

| Field | Required | Meaning |
|---|---|---|
| `contract_version` | yes | The integer `1`. |
| `as_of` | yes | When the tool's books were last brought up to date: ISO 8601 with offset or `Z`. |
| `currency` | yes | `"EUR"`. Anything else is refused. |
| `from` | no | The `from` of the request, echoed. When present it must match. |
| `expenses` | yes | Every private expense booked on or after `from`; an empty list when there are none. |
| `id` | yes | The tool's own identifier of the expense: stable, unique, never reused. At most 100 characters. |
| `booking_date` | yes | ISO `YYYY-MM-DD`, on or after `from`. |
| `amount_cents` | yes | Integer euro cents spent, **positive** (an expense of 12.34 is `1234`). A refund of a private expense is negative. |
| `counterparty` | no | Who was paid, as the tool knows it. |
| `description` | no | Free text. |
| `category_hint` | no | The tool's own category, if it has one. The dashboard may use it in a rule; it never trusts it blindly. |

Unknown extra fields are ignored. Amounts are JSON integers, never strings or decimals.

## What the dashboard does with it

- Each expense is stored once, by `id`. An expense that comes again with changed fields is updated;
  what the owner entered on it in the dashboard (a category set by hand, a note, a split) is kept.
- The answer is the **complete** list from `from` on: an expense the dashboard stored earlier with a
  booking date on or after `from` that is no longer in the answer was removed or rebooked in the
  tool, and is marked removed (kept, not counted, with what the owner entered on it).
- Anything else (no answer, a status other than 200, invalid JSON, a missing required field, a
  decimal amount, another currency or version, a `from` that does not match, a duplicate `id`, a
  `booking_date` before the requested `from`)
  changes nothing: what is stored stays and is shown as **stale**, with the reason. The token and
  the URL never appear in logs or error messages.
- The source is optional. Without it, nothing about it is shown and nothing fails.

## Trying it without a bookkeeping tool

A static file served by any web server on the same machine is a valid source: it leaves out `from`
and ignores the query. Because an expense before the requested `from` is refused, such a file only
works for a first fetch from its earliest date, which is enough to try the dashboard.
