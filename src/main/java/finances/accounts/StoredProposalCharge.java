package finances.accounts;

/** A stored link between a proposal (of a fixed cost, issues #71 and #212, or of an income source, issue #528) and a charge it rests on. */
public record StoredProposalCharge(long proposalId, long transactionId) {
}
