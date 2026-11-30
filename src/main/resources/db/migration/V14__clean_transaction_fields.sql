-- A clean counterparty, counterparty IBAN and description worked out from what the source delivered (issue #81).
-- A separate layer next to the delivered fields, which stay as they are: it can always be derived again, and it is not
-- part of a transaction's identity. Null means "not derived yet"; the pages then show the delivered fields, and
-- CleaningService fills the rows in at start-up and after each sync and import. clean_version is the pattern version
-- (CleanText.VERSION) that wrote the row, so a better set of patterns re-derives every row older than it.
alter table transactions add column clean_counterparty text;
alter table transactions add column clean_counterparty_iban text;
alter table transactions add column clean_description text;
alter table transactions add column clean_pattern text;
alter table transactions add column clean_version integer;
