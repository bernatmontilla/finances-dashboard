-- Issue #287 (docs/decisions/287-debt-links.md): the payments of a debt linked to the transactions that paid them. `debt_lender` is the
-- IBAN or name the payments of a debt go to (entered by hand); `debt_link` is a payment the owner confirmed, one transaction for at
-- most one debt; `debt_link_rejection` is a suggestion the owner dismissed for one debt. Written only by DebtService from the owner's
-- forms: no sync, import, restore or migration adds, changes or removes a row (hard rule 10). New tables only: no existing row changes.
--
-- Every row references `debt`, so a lender or a link needs a kind of debt (and a debt account cannot change kind away from debt while
-- its terms exist, which AccountService already checks). Only booked transactions are linked (DebtService checks). No `on delete`
-- action is declared on the transaction, as in V11: the one delete of a transaction in the application removes pending bank rows
-- only, so it can never reach a linked row.
create table debt_lender (
    account_id integer primary key references debt (account_id),
    counterparty_name text,
    counterparty_iban text,
    changed_at text not null,
    check (counterparty_name is not null or counterparty_iban is not null)
);

create table debt_link (
    transaction_id integer primary key references transactions (id),
    account_id integer not null references debt (account_id),
    linked_at text not null
);

create index debt_link_by_account on debt_link (account_id);

create table debt_link_rejection (
    account_id integer not null references debt (account_id),
    transaction_id integer not null references transactions (id),
    rejected_at text not null,
    primary key (account_id, transaction_id)
);
