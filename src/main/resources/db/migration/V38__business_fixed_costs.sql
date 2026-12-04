-- The business-fixed-costs source (issue #175, docs/contracts/business-fixed-costs-source.md): the fixed costs of the business, read from
-- the bookkeeping tool and shown only (never subtracted from *Business available*: the after-tax amount from the same tool counts them).
-- Nothing in these tables is entered by the owner, so a valid answer replaces the whole stored list. The owner's own `fixed_cost` table is
-- not touched. Moments are UTC text, dates are plain ISO dates. The token is a file in the data folder (secrets/), never in this database.

-- One row per fetch: when, how it was started and how it ended. `reason` is a short code, never a text from the source; `reason_field` is
-- the contract field a refusal concerns, from a fixed list of the application's own words. `as_of` is the answer's moment (null without a
-- valid answer), `stored` how many costs the fetch stored, `older_note` 1 for a valid answer older than the newest one applied (nothing was
-- written). Kept to the newest 100.
create table business_fixed_costs_fetch (
    id integer primary key autoincrement,
    started_at text not null,
    finished_at text not null,
    -- scheduled: the daily run; user: "Sync now"; test: the Test button.
    trigger text not null check (trigger in ('scheduled', 'user', 'test')),
    outcome text not null check (outcome in ('ok', 'failed')),
    reason text,
    reason_field text,
    as_of text,
    stored integer not null default 0,
    older_note integer not null default 0 check (older_note in (0, 1))
);

-- The `as_of` of the newest answer applied (a single row once there is one): the age of what is stored, and the point an older answer is
-- compared with. Not derived from the fetches, which are pruned.
create table business_fixed_costs_state (
    id integer primary key check (id = 1),
    applied_as_of text not null
);

-- The list of the newest answer applied: the tool's own id is the key. `amount_cents` is the cost per charge, `rhythm` one of the codes of
-- the owner's own fixed costs, `next_due` the next charge the tool has not seen paid.
create table business_fixed_cost (
    id text primary key,
    name text not null,
    amount_cents integer not null check (amount_cents >= 0),
    currency text not null check (currency = 'EUR'),
    rhythm text not null check (rhythm in ('monthly', 'two_monthly', 'quarterly', 'half_yearly', 'yearly')),
    next_due text not null,
    counterparty text
);
