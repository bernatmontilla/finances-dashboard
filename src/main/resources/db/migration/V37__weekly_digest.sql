-- Issue #322 (docs/decisions/322-weekly-digest.md): the weekly to-do digest. Additive only: two columns with defaults; no existing row changes value.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as the last two columns of notification_settings.csv):
--   notification_settings.digest_day: the ISO day of the week the digest is sent (1 = Monday ... 7 = Sunday); 7 is the default, and what an older
--   backup gets.
--   notification_settings.digest_time: the time of day (HH:mm, in the application's time zone); 19:00 is the default, and what an older backup gets.
alter table notification_settings add column digest_day integer not null default 7 check (digest_day between 1 and 7);
alter table notification_settings add column digest_time text not null default '19:00';
