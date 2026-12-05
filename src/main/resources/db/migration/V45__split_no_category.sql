-- A part of a split that has no category (issue #258, docs/decisions/258-split-no-category-part.md). This migration only creates a table: it
-- changes no existing row. What the owner enters is in tables of its own that no delivery, sync, import, restore or migration writes (hard rule 10).
-- Only CategoryService writes it, and removing a split clears it.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as split_no_category_parts.csv): an older backup restores
-- with the table empty.

-- It sits beside transaction_split_part, not in it: that table's category is not null and every reader joins category, so no reader changes meaning
-- unless it is told about this table. The amount has the sign of the transaction and is never 0. Positions are this kind of part's own, from 1.
create table split_no_category_part (
    id integer primary key autoincrement,
    transaction_id integer not null references transaction_split (transaction_id),
    position integer not null check (position > 0),
    amount_cents integer not null check (amount_cents <> 0),
    note text check (note is null or (length(note) > 0 and length(note) <= 200)),
    unique (transaction_id, position)
);
