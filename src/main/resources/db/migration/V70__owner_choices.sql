-- What the owner can choose about what happens by itself (docs/decisions/more-settings.md): one row. A null means the owner set nothing and the setting of
-- the installation applies, exactly as before; the other two start with what the app always did. They are the owner's choices, so they travel in a backup and
-- in the data export (automation_settings.csv).
--   sync_time: the time of the daily update, HH:mm in the application's time zone
--   *_days, bank_sync_hours: how old a figure may get before it is shown as out of date
--   spending_warning: when a category counts as well above its usual
--   file_after: after how many equal choices in a row a payment to that payee is filed without asking; 0 is never
create table automation_settings (
    id integer primary key check (id = 1),
    sync_time text check (sync_time is null or sync_time glob '[0-2][0-9]:[0-5][0-9]'),
    current_days integer check (current_days is null or current_days between 1 and 400),
    savings_days integer check (savings_days is null or savings_days between 1 and 400),
    investment_days integer check (investment_days is null or investment_days between 1 and 400),
    debt_days integer check (debt_days is null or debt_days between 1 and 400),
    bank_sync_hours integer check (bank_sync_hours is null or bank_sync_hours between 26 and 336),
    spending_warning text not null default 'normal' check (spending_warning in ('fewer', 'normal', 'more')),
    file_after integer not null default 2 check (file_after between 0 and 3),
    changed_at text
);
insert into automation_settings (id) values (1);

-- Which blocks Today shows and in which order: their names with a space between them, a minus before one that is hidden. Null is the order of the app.
alter table appearance add column today_blocks text;
