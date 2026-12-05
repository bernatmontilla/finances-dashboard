-- Issue #288 (docs/decisions/288-debt-fixed-cost.md): the fixed cost that stands for the monthly payment of a debt, so the account page of the
-- debt can link to it. One fixed cost for at most one debt, and one debt has at most one such fixed cost. Written only by DebtService from
-- the owner's form: no sync, import, restore or migration adds, changes or removes a row (hard rule 10); the row goes with the fixed cost
-- when the owner removes it (`on delete cascade`: it is the owner's own removal, and a link to nothing is no use). New table only.
create table debt_fixed_cost (
    account_id integer primary key references debt (account_id),
    fixed_cost_id integer not null unique references fixed_cost (id) on delete cascade,
    linked_at text not null
);
