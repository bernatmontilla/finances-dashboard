# Contract: business-fixed-costs source (version 1)

The business has fixed costs of its own: rent, insurance, the accountant, a phone. The bookkeeping tool knows them, and which charge
it has not yet seen paid. Any tool can tell the dashboard about them by offering one endpoint that answers as below. The dashboard
knows nothing else about the tool.

The dashboard **shows** these costs, with their age, among the business fixed costs and in *Still to come this month*. It does **not**
subtract them from any headline number: the after-tax amount from the same tool (`after-tax-source.md`) already counts them, so
*Business available* is exactly as it was. They are not added to the business fixed costs the owner entered in the dashboard either:
the two lists have different ages and different evidence, and each shows its own totals.

This file is a public interface (`AGENTS.md`, hard rule 4): change it only backwards-compatibly,
or add a version 2 next to it.

## Request

```
GET <configured URL>
Authorization: Bearer <configured token>      (left out when no token is configured)
Accept: application/json
```

The dashboard calls it at most once per sync (daily, and when the owner presses *Sync now*) and when the owner presses *Test the
source* in the settings, with a 10 second timeout for the exchange as a whole. It sends no body and no query parameters. The source
answers with the complete list of the business's fixed costs.

## Response

`200 OK`, `Content-Type: application/json`:

```json
{
  "contract_version": 1,
  "as_of": "2026-01-15T06:00:00Z",
  "currency": "EUR",
  "fixed_costs": [
    {
      "id": "fc-0007",
      "name": "Office rent",
      "amount_cents": 100000,
      "rhythm": "monthly",
      "next_due": "2026-02-01",
      "counterparty": "Example Landlord"
    }
  ]
}
```

| Field | Required | Meaning |
|---|---|---|
| `contract_version` | yes | The integer `1`. |
| `as_of` | yes | When the tool's books were last brought up to date: ISO 8601 with offset or `Z`. |
| `currency` | yes | The currency of the dashboard as an ISO 4217 code: `"EUR"`, unless its owner chose another one. Anything else is refused. |
| `fixed_costs` | yes | Every fixed cost of the business; an empty list when there are none. |
| `id` | yes | The tool's own identifier of the cost: stable and unique within the answer. At most 100 characters, with no space at either end; a longer one refuses the answer, it is never truncated. |
| `name` | yes | What it is called, a text that is not blank. |
| `amount_cents` | yes | Integer cents of **one charge**, 0 or more (a cost of 1,000.00 is `100000`). Within the safe integer range, up to 2^53 - 1. A negative, decimal or string amount refuses the answer. |
| `rhythm` | yes | How often it is charged: `monthly`, `two_monthly` (every two months), `quarterly`, `half_yearly` or `yearly`. Anything else refuses the answer. |
| `next_due` | yes | ISO `YYYY-MM-DD`: the date of the next charge the tool has **not** seen paid. |
| `counterparty` | no | Who is paid, as the tool knows it. |

Unknown extra fields are ignored. Amounts are JSON integers, never strings or decimals.

## What the dashboard does with it

### Storing

- A valid answer **replaces the whole stored list**, an empty list included: the answer is the complete list, so a cost that is no
  longer in it was ended or removed in the tool. Nothing on these rows is entered in the dashboard, so nothing the owner entered is
  lost, and the dashboard's own fixed costs are never read or changed by it.
- An answer whose `as_of` is older than the stored one is a valid answer that changes nothing. The fetch is recorded as having
  gone well, with a note that the answer was older than what is known.
- The costs are stored with their `id`; reading the same answer twice stores nothing twice.

### Showing

- **Fixed costs page**, under the business costs: a part *From the bookkeeping tool* with its own total per month and per year, and
  every cost with its amount, rhythm, next due date and counterparty. The total per year is the sum of `amount_cents` times the
  charges per year of its rhythm; per month is a twelfth of that, **rounded up** (a cost is never shown lower than it is), as for the
  dashboard's own fixed costs.
- **Still to come this month** (the overview): every cost whose `next_due` is on or before the last day of the current month, in the
  dashboard's time zone, with their total. A `next_due` before today is marked *date passed, not marked as paid*. A cost due in a
  later month is on the fixed costs page only.
- Both show the age of the list (the `as_of`) as every figure's age is shown, and the *Stale* mark below.

### Age and stale

- A stored list whose `as_of` is older than the configured age limit (default 48 hours, `finances.freshness.business-fixed-costs-hours`)
  is shown as **stale**, even when the last request succeeded. A static file with an old `as_of` therefore goes stale, as it should.
- An `as_of` up to 5 minutes after the dashboard's own clock (exactly 5 minutes included) is accepted and counts as zero seconds old;
  one more than 5 minutes ahead is refused like any other invalid answer, with the reason *dated in the future*.
- A fetch that failed makes what is stored stale with the reason, until a later fetch goes well.

### Refusal

- Anything invalid changes nothing: no answer, a status other than 200, invalid JSON or a duplicate key, a missing required
  field, a decimal, negative or out-of-range amount, another currency or version, an unknown `rhythm`, a list whose total per year does not fit a 64-bit integer, a `next_due` that is not a date, a
  duplicate `id`, an `id` over 100 characters, an `as_of` more than 5 minutes ahead. What is stored stays and is shown as **stale**,
  with the reason.
- The reason names only the rule and the field that failed. No token, URL, `id`, name, counterparty or amount appears in logs or
  error messages.
- Transport limits: the answer is read up to 256 KiB (a larger body is refused), the exchange as a whole takes at most 10 seconds, a
  redirect is not followed (the token must not reach another host) and counts as a status other than 200, and a duplicate key in a
  JSON object refuses the answer.
- The source is optional. Without it nothing about it is shown and nothing fails.

## Trying it without a bookkeeping tool

A static file served by any web server on the same machine is a valid source: the dashboard sends no query, so there is nothing for it
to ignore. Its `as_of` goes stale after the age limit, like any other. `docs/install.md` has an example.
