/**
 * The only package that may open a network connection, and only to hosts the installer
 * configured (AGENTS.md hard rule 7): the Enable Banking API host, the after-tax source (the one URL
 * under {@code finances.outbound.after-tax.url}), the private-expenses source, the business-fixed-costs source ({@code finances.outbound.business-fixed-costs.url}) and the notification channel (the one topic URL under
 * {@code finances.outbound.ntfy.url}, or the one the owner set in Settings). A guard test keeps the rest of the code from opening connections.
 */
package finances.outbound;
