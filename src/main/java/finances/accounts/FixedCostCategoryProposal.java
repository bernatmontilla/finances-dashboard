package finances.accounts;

/**
 * The category proposed for a fixed cost that has none (issue #387): that of its newest matched payment, as
 * {@link FixedCostService#offeredCategory} works it out. A proposal only; nothing is stored until the owner confirms it.
 */
public record FixedCostCategoryProposal(FixedCost cost, long categoryId) {
}
