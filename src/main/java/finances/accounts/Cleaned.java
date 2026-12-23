package finances.accounts;

/**
 * What {@link CleanText} makes of one transaction's delivered counterparty, IBAN and description. A separate,
 * re-derivable layer next to the delivered fields (issue #81): the counterparty and the IBAN may be null, the
 * description is never null.
 *
 * @param pattern the pattern that read the description: {@code card}, {@code cash}, {@code sepa-labelled},
 *     {@code sepa-slash}, {@code es-card}, {@code es-transfer}, {@code es-debit}, or {@code none} when nothing matched and the delivered text is kept
 */
record Cleaned(String counterparty, String counterpartyIban, String description, String pattern) {
}
