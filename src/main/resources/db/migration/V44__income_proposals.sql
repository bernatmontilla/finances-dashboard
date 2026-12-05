-- Income source proposals (issue #167): incoming private money that repeats, proposed as an income source the way V13 proposes fixed costs.

-- A proposal is derived data: `IncomeProposalService.detect()` works them out after a sync or an import and keeps the rows (one per payer,
-- `group_key`, so an id stays the same from one run to the next). A proposal never changes a number until the owner confirms it through
-- the add form of the income page. `name_key` is the payer name as `TransactionService.normalise` writes it; `counterparty_iban` is null
-- for a payer that has no IBAN. There is no scope: income is private only.
create table income_proposal (
    id integer primary key autoincrement,
    group_key text not null unique,
    name text not null,
    counterparty_name text,
    counterparty_iban text,
    name_key text not null,
    amount_cents integer not null check (amount_cents > 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    rhythm text not null check (rhythm in ('monthly', 'two_monthly', 'quarterly', 'half_yearly', 'yearly')),
    first_due text not null,
    latest_booked text not null,
    detected_at text not null
);

-- The payments a proposal rests on. The transaction has no `on delete` action, as in V13: only booked rows are read, and the one delete
-- of a transaction removes pending bank rows only.
create table income_proposal_charge (
    proposal_id integer not null references income_proposal (id) on delete cascade,
    transaction_id integer not null references transactions (id),
    primary key (proposal_id, transaction_id)
);

-- "Not an income source": what the owner rejected is owner-entered data and survives a sync, an import, a restore and a migration (hard
-- rule 10); only the owner's undo deletes a row. A rejection holds the payer (the IBAN, else `name_key`) and the amount the proposal had;
-- a later proposal is hidden while its amount is within the matching tolerance of that amount, so a raise beyond it is proposed again.
-- No range is stored: the tolerance is `ReservationService.amountClose`, the one rule.
create table income_rejection (
    id integer primary key autoincrement,
    counterparty_iban text,
    name_key text not null,
    name text not null,
    amount_cents integer not null check (amount_cents > 0),
    rejected_at text not null
);
