-- Which after-tax source a fetch record came from (issue #625), stamped as the values of V56 are (issue #45): the fingerprint of the configured
-- address's scheme, host and path, never the address itself. Null means "not stamped yet" and is read as the current source; it is stamped at
-- the first start that has an address. A fetch record with another fingerprint is shown as made from an earlier source. Nothing is deleted.
alter table after_tax_fetch add column source_fingerprint text;
