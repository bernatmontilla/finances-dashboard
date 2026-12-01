-- Issue #124 (docs/decisions/124-investment-put-in.md): what the owner put into an investment account (a deposit) or took out of it
-- (a withdrawal), so the account page can show gain or loss next to the value. Entered by hand only; nothing writes this table but the
-- owner's form (hard rule 10). `amount_cents` is signed: positive is a deposit, negative a withdrawal. A new table only: no existing row changes.
create table investment_flow (
    id integer primary key autoincrement,
    account_id integer not null references account (id),
    flow_date text not null,
    amount_cents integer not null check (amount_cents <> 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    entered_at text not null
);

create index investment_flow_by_account on investment_flow (account_id, flow_date);
