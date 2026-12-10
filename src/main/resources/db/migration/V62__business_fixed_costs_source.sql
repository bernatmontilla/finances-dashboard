-- Which business-fixed-costs source the stored list and the fetch records came from (issue #626), as the after-tax values of V56 and V59 are
-- stamped (issues #45, #625): the fingerprint of the configured address's scheme, host and path, never the address itself. The list is one
-- answer that replaces the last, so one stamp on the state row covers every stored cost. Null means "not stamped yet" and is read as the
-- current source; it is stamped at the first start that has an address. A list with another fingerprint is set apart, and a fetch record with
-- another fingerprint is shown as made from an earlier source. Nothing is deleted.
alter table business_fixed_costs_state add column source_fingerprint text;
alter table business_fixed_costs_fetch add column source_fingerprint text;
