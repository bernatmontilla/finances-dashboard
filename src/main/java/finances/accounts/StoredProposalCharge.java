package finances.accounts;

/** A stored link between a fixed cost proposal and a charge it rests on (issues #71 and #212). */
public record StoredProposalCharge(long proposalId, long transactionId) {
}
