-- Issue #439 (docs/decisions/439-business-available-notification.md): a notification when Business available is low. Additive only: one column with a
-- default; no existing row changes value.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as the last column of notification_settings.csv):
--   notification_settings.business_available_below_cents: the threshold, in cents, below which "Business available" is announced. 0 (the default, and
--   what an older backup gets) means only below zero.
-- The episode of the new kind is stored in the existing notification_episodes table (kind is its key), which holds no owner-entered data.
alter table notification_settings add column business_available_below_cents integer not null default 0
    check (business_available_below_cents between 0 and 100000000);
