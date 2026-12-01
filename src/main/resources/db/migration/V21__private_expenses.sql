-- The private-expenses source (issue #117, docs/contracts/private-expenses-source.md): private things paid from a business account,
-- read from the bookkeeping tool. The expenses are ordinary rows of `transactions` (source 'bookkeeping', on one dedicated account);
-- this migration only adds the record of the fetches and the moment of the newest answer applied, and refuses a second dedicated account.
-- Moments are UTC text, dates are plain ISO dates. The token is a file in the data folder (secrets/), never in this database.

-- At most one account of the new source: the account the expenses are stored on.
create unique index account_one_bookkeeping on account (source) where source = 'bookkeeping';

-- One row per fetch: when, how it was started and how it ended. `reason` is a short code, never a text from the source: for a failure
-- what went wrong; for a guarded fetch 'would_remove'. `requested_from` is the booking date asked for; `as_of` the answer's moment
-- (null when there was no valid answer). The counts are what the fetch did; `would_remove` is what a guarded fetch would have removed;
-- `older_note` is 1 for a valid answer older than the newest one applied (nothing was written). Kept to the newest 100.
create table private_expenses_fetch (
    id integer primary key autoincrement,
    started_at text not null,
    finished_at text not null,
    -- scheduled: the daily run; user: "Sync now"; test: the Test button; full: "Fetch everything"; confirm: "Confirm removal".
    trigger text not null check (trigger in ('scheduled', 'user', 'test', 'full', 'confirm')),
    outcome text not null check (outcome in ('ok', 'failed', 'guarded')),
    reason text,
    -- the contract field a refusal concerns, from a fixed list of the application's own words; null otherwise
    reason_field text,
    requested_from text not null,
    as_of text,
    added integer not null default 0,
    updated integer not null default 0,
    removed integer not null default 0,
    restored integer not null default 0,
    would_remove integer not null default 0,
    older_note integer not null default 0 check (older_note in (0, 1))
);

-- The `as_of` of the newest answer applied (a single row once there is one): the age of what is stored, and the point an older answer
-- is compared with. Not derived from the fetches, which are pruned.
create table private_expenses_state (
    id integer primary key check (id = 1),
    applied_as_of text not null
);
