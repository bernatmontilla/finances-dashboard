-- Which private-expenses source the applied answer and the fetch records came from (issue #681), as the business fixed costs of V62 and the
-- after-tax values of V56 and V59 are stamped (issues #626, #45, #625): the fingerprint of the configured address's scheme, host and path, never
-- the address itself. The expenses are ordinary transactions and get no stamp: the one on the state row says where the applied answer came from.
-- Null means "not stamped yet" and is read as the current source; it is stamped at the first start that has an address. While the state row has
-- another fingerprint than the configured address, fetching is held until the owner answers. A fetch record with another fingerprint is shown as
-- made from an earlier source. Nothing is deleted.
alter table private_expenses_state add column source_fingerprint text;
alter table private_expenses_fetch add column source_fingerprint text;
