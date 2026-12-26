# Contract: private-expenses source (version 1)

Private things are sometimes paid from a business account, for example with the company card. The
dashboard does not show business accounts' transactions; the bookkeeping tool does, and it already
knows which payments it booked as private. Any tool can tell the dashboard about them by offering
one endpoint that answers as below. The dashboard knows nothing else about the tool.

The dashboard counts these expenses as private spending (in categories, budgets, the monthly and
yearly review) and, because the business paid them for the owner, also as income from the business;
money the tool booked to one of the owner's own accounts is counted as neither (*Money between own
accounts, and income from the business* below). It does **not** subtract them from any headline
number: the money left the business account, and *Business available* already reflects that through
the after-tax source.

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
*Sync now*), with a 10 second timeout for the exchange as a whole, and asks for the last 90 days,
counted back from today's date in the dashboard's configured time zone. The first time, and when the
owner presses *Fetch everything* in the source status, it asks from as far back as it wants (for
example the start of last year).

A booking dated before the 90-day window that the tool adds later (a March expense booked in July)
is not in the daily answer. It is picked up only by a full fetch (*Fetch everything*); the daily
answer cannot see it, and the dashboard says so in the source status.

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
      "counterparty_iban": "NL10SHOP0000000101",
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
| `currency` | yes | The currency of the dashboard as an ISO 4217 code: `"EUR"`, unless its owner chose another one. Anything else is refused. |
| `from` | no | The `from` of the request, echoed. When present it must match. |
| `expenses` | yes | Every private expense booked on or after `from`; an empty list when there are none. |
| `id` | yes | The tool's own identifier of the expense: stable, unique, never reused. At most 100 characters; a longer one refuses the answer, it is never truncated. |
| `booking_date` | yes | ISO `YYYY-MM-DD`, on or after `from`. |
| `amount_cents` | yes | Integer cents spent, **positive** (an expense of 12.34 is `1234`). A refund of a private expense is negative. Within the safe integer range, from -(2^53 - 1) to 2^53 - 1. |
| `counterparty` | no | Who was paid, as the tool knows it. |
| `counterparty_iban` | no | The IBAN the business account paid to (or, for a refund, received from), as the bank delivered it. The dashboard compares it after removing spaces and upper-casing it; it is at most 34 characters. A malformed or longer value is not a reason to refuse the answer: that expense counts as a private purchase. Added later to version 1; a source without it stays valid. The dashboard uses it to recognise money moved to or from the owner's own accounts (*Money between own accounts* below). |
| `description` | no | Free text. |
| `category_hint` | no | The tool's own category, if it has one. The dashboard may use it in a rule; it never trusts it blindly. |

Unknown extra fields are ignored. Amounts are JSON integers, never strings or decimals.

## What the dashboard does with it

### Storing

- Each expense is stored once, by `id`. An expense that comes again with changed fields is updated;
  what the owner entered on it in the dashboard (a category set by hand, a note, a split) is kept.
- **Sign and account.** The dashboard stores spending as a negative amount: the stored amount is
  `-amount_cents`, so a refund (a negative `amount_cents`) is stored as a positive amount that lowers
  spending (and lowers the matching income from the business, see below); it is never income of its own. The expenses are stored with scope *private* on a dedicated
  account for this source that holds no balance and is left out of every balance, every headline
  number and every transfer match. They therefore count in categories, budgets and the reviews, and
  change no headline number, *Private free to spend* included.
- **Split.** A split the owner made on an expense is never rescaled. When the tool changes the
  amount of a split expense, the new amount is stored, the split is kept as the owner made it, and
  the expense is flagged in the source status as *split no longer adds up* until the owner fixes it.

### Removal

The answer is the **complete** list from `from` on, so an expense the dashboard stored earlier with a
booking date on or after `from` that is no longer in the answer was removed or rebooked in the tool.

- Such an expense is marked removed: kept, not counted, with what the owner entered on it. The source
  status shows how many were marked removed by the last fetch.
- An answer that would mark **every** stored expense in its window as removed (an empty list while
  expenses are stored, as after a reinstalled tool or a wrong ledger), or more than 20 of them at
  once, is not applied. Nothing changes, the source is shown as **stale** with the reason *would
  remove N expenses*, and the owner can confirm the removal in the source status. A later answer
  that no longer removes that many is applied as usual.
- An `id` that was marked removed and comes back is restored, with what the owner entered on it.

### Age and stale

- A stored list whose `as_of` is older than the configured age limit (default 48 hours) is shown as
  **stale**, even when the last request succeeded. A static file with an old `as_of` therefore goes
  stale, as it should.
- An `as_of` up to 5 minutes after the dashboard's own clock (exactly 5 minutes included) is
  accepted and counts as zero seconds old; one more than 5 minutes ahead is refused like any other
  invalid answer, with the reason *dated in the future*.
- An answer whose `as_of` is older than the stored one is a valid answer that changes nothing: no
  expense is updated or marked removed by it. The fetch is recorded as having gone well, with a note
  that the answer was older than what is known.

### Refusal

- Anything else invalid (no answer, a status other than 200, invalid JSON, a missing required
  field, a decimal amount or an amount beyond the safe integer range, another currency or version, a
  `from` that does not match, a duplicate `id`, an `id` over 100 characters, a `booking_date` before
  the requested `from`) changes nothing: what is stored stays and is shown as **stale**, with the
  reason.
- The reason names only the field and the rule that failed. No token, URL, counterparty,
  counterparty IBAN, description, amount or `id` appears in logs or error messages.
- Transport limits, the same as the after-tax source: the answer is read up to 8 MiB (sized for
  two years of expenses; a larger body is refused), the exchange as a whole takes at most 10
  seconds, a redirect is not followed (the token must not reach another host) and counts as a
  status other than 200, and a duplicate key in a JSON object refuses the answer.
- The source is optional. Without it, nothing about it is shown and nothing fails.

## Money between own accounts, and income from the business

The tool may report **everything it booked to private** from the business account, without telling
transfers to the owner's own accounts apart from private purchases: for the books they are the same
(an owner's withdrawal). The dashboard tells them apart, because it knows the owner's IBANs:

- An expense whose `counterparty_iban` is one of the owner's own IBANs (the IBAN of an account in the
  dashboard, or one on its list of own IBANs; compared as above) is **money moved between own
  accounts**. This is a one-sided movement seen from the business account, not a *Transfer* in the
  sense of the product words (a pair of bank transactions); the owner's own account holds the other
  half as an ordinary bank transaction. It is stored and
  shown as such, but counts here as neither spending nor income: the owner's own account receives it,
  and that bank transaction is where it counts (as income, when the owner links it to an income
  source such as the transfers from the business).
- Every other expense was paid by the business for the owner, so it counts **twice in the private
  picture, once each way**: as private spending (in its category, budget and the reviews) and as
  income paid by the business. Their net effect on the savings rate is therefore zero, and the
  monthly review shows both. A refund lowers both, spending and the income from the business; the owner's category, note and
  split on an expense are kept when a later fetch changes its `counterparty_iban` and so how it counts.
- Without `counterparty_iban` an expense counts as a private purchase.

The dashboard reads no transactions of business accounts, so an expense the tool reports is stored
once, from this source (counted as spending and income as above). What else moves between the owner's accounts around it:

- Money the owner moves from a private account back to the business account (for example repaying
  a company-card expense) **lowers the income from the business** by that amount, automatically: the
  dashboard recognises it by the counterparty IBAN being one of the owner's own IBANs with scope
  *business*. It is not spending. So "income from the business" is what the business paid out for
  or to the owner, minus what the owner paid back; a repaid company-card purchase nets to zero
  income and leaves its spending. Decided by the owner on 1 Dec 2026. The tool reports the expense
  as usual; it does not need to know about the repayment.
- The business pays the owner money (a reimbursement or a salary): income on the private account, as
  an irregular income source, not a transfer and not a reduction of any expense.
- The tool must not report the same expense twice under two ids, and must not report an expense the
  owner paid from a private account: that one is already a bank transaction.

## Trying it without a bookkeeping tool

A static file served by any web server on the same machine is a valid source: it leaves out `from`
and ignores the query. Because an expense before the requested `from` is refused, such a file only
works for a first fetch from its earliest date, which is enough to try the dashboard. Its `as_of`
goes stale after the age limit, like any other.
