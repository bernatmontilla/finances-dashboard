-- Which after-tax source a value came from (issue #45). The fingerprint is a SHA-256 of the configured address's scheme, host and path
-- (never its port, user info or query), lower-case hex; the address itself is never stored. Null means "not stamped yet": it is read as the
-- current source and is stamped at the first start that has an address configured. A value whose fingerprint differs from the current one is
-- set apart (not the current value, not in the history), never deleted by anything but the owner's own "Remove the old history".
alter table after_tax_value add column source_fingerprint text;
