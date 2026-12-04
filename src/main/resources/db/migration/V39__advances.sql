-- Money advanced for someone else (issue #156, docs/decisions/156-advances.md). This migration only creates tables: it changes no existing row.
-- What the owner enters is in tables of its own that no delivery, sync, import, restore or migration writes (hard rule 10). Only CategoryService
-- writes split_advance (a part of a split that is advanced for a person instead of put in a category), and only AdvanceService writes
-- advance_settlement (an incoming transaction that pays an advance back, wholly or in part). The open rest of an advance is worked out when read.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as advances.csv and advance_settlements.csv): an older
-- backup restores with both tables empty.

-- An advanced part. It sits beside transaction_split_part, not in it: that table's category is not null and every reader joins category, so an
-- advance counts in no category, budget, review, forecast or runway. The amount has the sign of the transaction (below zero: only money out can
-- be advanced). Positions are the advanced parts' own, from 1.
create table split_advance (
    id integer primary key autoincrement,
    transaction_id integer not null references transaction_split (transaction_id),
    position integer not null check (position > 0),
    amount_cents integer not null check (amount_cents < 0),
    person text not null check (length(person) between 1 and 100),
    note text check (note is null or (length(note) > 0 and length(note) <= 200)),
    unique (transaction_id, position)
);

-- What an incoming transaction pays back of an advance. The amount is more than zero; the amounts of one transaction add up to its own amount
-- (checked by the service, not by the database).
create table advance_settlement (
    advance_id integer not null references split_advance (id),
    transaction_id integer not null references transactions (id),
    amount_cents integer not null check (amount_cents > 0),
    set_at text not null,
    primary key (advance_id, transaction_id)
);
create index advance_settlement_by_transaction on advance_settlement (transaction_id);
