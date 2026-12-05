-- Issue #135 (docs/decisions/135-accent-insensitive-search.md): the transactions search ignores accents and any case of a letter.
-- Additive only: one nullable column and a trigger; no existing row changes value and no owner-entered data is touched.
--
-- transactions.search_text is derived, never entered: the delivered and the clean counterparty and description, folded (lower case, accents
-- removed), joined by a line break. NULL means "not derived yet": the application fills it (TransactionService, before a search) and the trigger
-- below sets it back to NULL whenever one of the four texts is written, so a write path that does not know about it can never leave it out of date.
-- It is in a backup (the whole database file) and not in the data export; an older backup gets the column empty and is filled on the first search.
alter table transactions add column search_text text;

create trigger transactions_search_text_stale
after update of counterparty_name, description, clean_counterparty, clean_description on transactions
begin
    update transactions set search_text = null where id = new.id and search_text is not null;
end;

-- The rows still to derive: the check before every search reads one entry of it.
create index transactions_search_text_todo on transactions (id) where search_text is null;
