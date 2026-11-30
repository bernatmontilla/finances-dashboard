-- Monthly budgets per private category (issue #119, docs/decisions/119-budgets.md).
-- What the owner enters is a table of its own that a delivery, a sync, an import and a restore never write (hard rule 10); only
-- BudgetService writes it. This migration only creates the table: it sets no budget and changes no existing row. What was spent is
-- never stored, it is worked out when read from the booked transactions.

-- A row means "from this month on, the limit is X"; a null limit means the budget was removed from that month on. The limit of a month
-- is the row with the greatest from_month not after it, so a change never touches an earlier month. Setting, changing or removing
-- writes the row of the current month, and doing it twice in one month overwrites that row.
create table budget (
    category_id integer not null references category (id),
    from_month text not null check (from_month glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]'),
    limit_cents integer check (limit_cents is null or limit_cents > 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    set_at text not null,
    primary key (category_id, from_month)
);
