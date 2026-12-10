-- Writing off an advance (issue #517, docs/decisions/517-write-off-an-advance.md). This migration only creates a table: it changes no existing row.
-- An advance that will not be paid back (or only partly) is written off: what is still open of it then counts as the owner's spending, in the
-- booking month of the advance, in the private category the owner picked here. Only AdvanceService writes this table, and only from the owner's own
-- action (write off, undo): no delivery, sync, import, restore or migration writes it (hard rule 10). The amount is not stored: it is worked out when
-- read, like the open rest of an advance (the size minus the repayments whose incoming row still counts).
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as new columns at the end of advances.csv): an older backup
-- restores with the table empty.
create table advance_writeoff (
    advance_id integer primary key references split_advance (id),
    category_id integer not null references category (id),
    written_off_at text not null
);
create index advance_writeoff_by_category on advance_writeoff (category_id);
