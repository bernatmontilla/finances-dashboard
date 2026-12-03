-- Issue #309 (docs/decisions/309-inbox-start-date.md): the day the review inbox starts asking, one row. A transaction booked before it never
-- appears in the inbox or its counts (the category rules still apply to it). It is owner-entered data: it travels in a backup (the whole
-- database file) and in the data export (inbox_start.csv). The default is the first day of the previous month (UTC) at the moment this
-- migration runs. `changed_at` is the moment (UTC) of the last save and stays empty until the owner first saves.
create table review_inbox_start (
    id integer primary key check (id = 1),
    start_date text not null,
    changed_at text
);
insert into review_inbox_start (id, start_date) values (1, date('now', 'start of month', '-1 month'));
