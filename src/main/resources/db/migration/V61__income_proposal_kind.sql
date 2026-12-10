-- Irregular income proposals (issue #530): a payer that paid in several recent months on no rhythm is proposed as an irregular income
-- source with an expected amount, next to the repeating ones of V46.

-- `income_proposal` and `income_proposal_charge` are derived data only (`IncomeProposalService.detect()` works them out and keeps them), so
-- they are dropped and made again with a `kind`: SQLite cannot loosen the `not null` of `rhythm` and `first_due` in place. They fill again
-- at the next detection, which the start-up runs last of its steps (#527). `income_rejection` is the owner's and every other table of
-- the owner are not touched (hard rule 10); V46 is not edited.
drop table income_proposal_charge;
drop table income_proposal;

create table income_proposal (
    id integer primary key autoincrement,
    group_key text not null unique,
    name text not null,
    counterparty_name text,
    counterparty_iban text,
    name_key text not null,
    -- A repeating proposal: the newest payment's amount. An irregular one: the typical monthly total (the median).
    amount_cents integer not null check (amount_cents > 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    kind text not null default 'repeating' check (kind in ('repeating', 'irregular')),
    rhythm text check (rhythm in ('monthly', 'two_monthly', 'quarterly', 'half_yearly', 'yearly')),
    first_due text,
    latest_booked text not null,
    detected_at text not null,
    -- Only a repeating proposal has a rhythm and a first date.
    check ((kind = 'repeating' and rhythm is not null and first_due is not null)
        or (kind = 'irregular' and rhythm is null and first_due is null))
);

create table income_proposal_charge (
    proposal_id integer not null references income_proposal (id) on delete cascade,
    transaction_id integer not null references transactions (id),
    primary key (proposal_id, transaction_id)
);
