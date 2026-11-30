-- Splitting one transaction over several categories (issue #99, docs/decisions/99-splits.md).
-- What the owner enters is in tables of its own that a delivery never writes (hard rule 10, decisions 81/88). This migration only
-- creates tables: it splits no row and changes no existing one. Only CategoryService writes them.

-- A split exists for a transaction while this row does. `amount_cents` is the transaction's amount when the split was saved: when the
-- bank later changes the amount, the two differ and the split needs review (worked out when read, so a sync writes nothing here).
create table transaction_split (
    transaction_id integer primary key references transactions (id),
    amount_cents integer not null,
    set_at text not null
);

-- The parts. The amount has the sign of the transaction and is never 0; a part has an id of its own so that something built on splits
-- can refer to it later. The sum of the parts is the amount the split was made for (checked by the service, not by the database).
create table transaction_split_part (
    id integer primary key autoincrement,
    transaction_id integer not null references transaction_split (transaction_id),
    position integer not null check (position > 0),
    amount_cents integer not null check (amount_cents <> 0),
    category_id integer not null references category (id),
    note text check (note is null or (length(note) > 0 and length(note) <= 200))
);
create unique index transaction_split_part_position on transaction_split_part (transaction_id, position);
create index transaction_split_part_by_category on transaction_split_part (category_id);
