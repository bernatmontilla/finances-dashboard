-- The language every page and notification is written in, the owner's choice (docs/decisions/languages.md): English until another one is chosen. It is kept
-- beside the theme and the currency, so it travels in a backup and in the data export (appearance.csv, last column). Which languages exist is the
-- application's to say (finances.money.Language): a value it does not know is read as English.
alter table appearance add column language text not null default 'en' check (length(trim(language)) > 0);
