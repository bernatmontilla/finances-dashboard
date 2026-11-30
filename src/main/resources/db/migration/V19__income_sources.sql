-- Income sources (issue #118, docs/decisions/118-income-sources.md): where the private income comes from, entered by hand.
--
-- Everything here is the owner's data. Only IncomeService writes these tables; no sync, import, recognition, restore or migration does
-- (hard rule 10). What was received is never stored: it is worked out when read from the booked incoming transactions, so only the
-- owner's decisions live here. This migration only adds; it creates no row.
--
-- A repeating source has an amount, a rhythm and a first expected date (like a fixed cost); an irregular one has none of them and gets an
-- expected amount per month in `income_expected`. The payer is the counterparty that pays it (an IBAN in compact upper-case form, else a
-- name); the check constraints keep the two kinds apart.
create table income_source (
    id integer primary key autoincrement,
    name text not null check (length(trim(name)) > 0),
    kind text not null check (kind in ('repeating', 'irregular')),
    amount_cents integer check (amount_cents is null or amount_cents > 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    rhythm text check (rhythm is null or rhythm in ('monthly', 'two_monthly', 'quarterly', 'half_yearly', 'yearly')),
    first_due text check (first_due is null or first_due glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'),
    ended_on text check (ended_on is null or ended_on glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'),
    counterparty_name text,
    counterparty_iban text,
    created_at text not null,
    changed_at text,
    check (
        (kind = 'repeating' and amount_cents is not null and rhythm is not null and first_due is not null)
        or (kind = 'irregular' and amount_cents is null and rhythm is null and first_due is null and ended_on is null)
    )
);

-- The expected amount of an irregular source for one month (`YYYY-MM`).
create table income_expected (
    source_id integer not null references income_source (id) on delete cascade,
    month text not null check (month glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]'),
    amount_cents integer not null check (amount_cents > 0),
    set_at text not null,
    primary key (source_id, month)
);

-- The owner's word about one incoming transaction: it belongs to this source in this month, or (`source_id` null) it is no income of any
-- source, whatever its payer. It beats the payer match. As in V9 and V11 no `on delete` action is declared on the transaction: the one
-- delete of a transaction (TransactionService.deliverFromBank) removes pending rows only, and only booked rows can be chosen.
create table income_choice (
    transaction_id integer primary key references transactions (id),
    source_id integer references income_source (id) on delete cascade,
    month text check (month is null or month glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]'),
    chosen_at text not null,
    check ((source_id is null and month is null) or (source_id is not null and month is not null))
);

create index income_choice_by_source on income_choice (source_id);
