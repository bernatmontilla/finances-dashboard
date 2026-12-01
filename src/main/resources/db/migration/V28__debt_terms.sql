-- Issue #125 (docs/decisions/125-debt-terms.md): the terms of a debt account, entered by hand only. `debt` holds the kind of a debt
-- (general loan or student loan); `debt_terms` is the history of its yearly interest rate and monthly payment, each row with the day it
-- applies from. A payment of 0 is a pause (a student loan only). Nothing writes these tables but the owner's forms (hard rule 10). New
-- tables only: no existing row, and not the `account` table, changes.
create table debt (
    account_id integer primary key references account (id),
    debt_kind text not null check (debt_kind in ('general', 'student')),
    entered_at text not null
);

create table debt_terms (
    id integer primary key autoincrement,
    account_id integer not null references account (id),
    applies_from text not null,
    rate_thousandths integer not null check (rate_thousandths >= 0 and rate_thousandths <= 100000),
    monthly_amount_cents integer not null check (monthly_amount_cents >= 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    entered_at text not null
);

create unique index debt_terms_by_account_day on debt_terms (account_id, applies_from);
