-- Issue #126 (docs/decisions/126-savings-goals.md): a savings goal on a savings or investment account, entered by hand. Nothing writes this
-- table but the owner's forms (hard rule 10); progress, what is still needed and the monthly amount are worked out on read, never stored.
-- `share_cents` is the part of the account's balance set aside for the goal; null means the whole balance (allowed for one open goal
-- on an account only). `status` is the owner's own choice: active, paused or reached (kept as history). A new table only: no existing row changes.
create table savings_goal (
    id integer primary key autoincrement,
    account_id integer not null references account (id),
    name text not null check (length(trim(name)) > 0),
    target_cents integer not null check (target_cents > 0),
    currency text not null default 'EUR' check (currency = 'EUR'),
    target_date text,
    share_cents integer check (share_cents is null or share_cents >= 0),
    status text not null default 'active' check (status in ('active', 'paused', 'reached')),
    created_at text not null,
    changed_at text
);

create index savings_goal_by_account on savings_goal (account_id, status);
