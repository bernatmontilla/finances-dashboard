# The dashboard in Dutch and Spanish

The owner asked for the app to work for people who do not read English.

- **One language per installation**, under *Settings, Appearance*: English, Nederlands or Español. Not the language of the browser: one person uses an
  installation, notifications are written without a browser, and a phone and a laptop set up differently would show two dashboards. It starts in
  English. Before the first account, *Today* offers the other languages by their own name, because who needs one cannot read the page. An installation
  that exists stays in English.
- **Where it lives.** The column `appearance.language`, read with the currency (`main-currency.md`) and handed to `finances.money.Regional`. A page gets it
  through the `LocaleResolver` in `RegionalRefresh`; code outside a page asks `Language.text(key)`. A code this version does not know is read as English.
- **The texts** are in `messages.properties` (English) and in `messages_nl.properties` and `messages_es.properties`, with the same keys in the same order.
  `LanguageGuardTest` fails for a key that is missing, for other placeholders than in English and for an apostrophe that would hide a placeholder, so **a new text
  is written in all three files in the same PR**. `DemoDataTest` walks every page of the demo in both languages and finds English that is left.
- **Amounts** follow the language, not the currency: `€1,234.56`, `€ 1.234,56`, `1.234,56 €`. The minus always comes first. A field to change
  shows a decimal comma where the language has one; typing either is understood, as before. Files never follow the language: an export, a backup and
  the contracts keep the point.
- **Dates**: `5 March 2027`, `5 maart 2027`, `5 de marzo de 2027` (`DateText`).
- **Names the application gave.** A new installation starts with thirteen categories, which are rows and not texts. When the language changes, a starter
  category that still has its built-in name gets the one in the new language; so do the income source *Paid by the business* and the account of the
  bookkeeping. A name the owner chose never changes, and a starter whose new name is taken keeps the old one (hard rule 10). The new Dutch and
  Spanish names are among the words in `shops/kinds.properties`, so suggestions for new shops go on.
- **Not translated**: what the bank and the owner wrote, the error page of the browser, the documentation, and what the log says.
- The translations were written by an AI with the word list below and read back page by page; a native reader has not checked them.

## The words

| English | Dutch (*je*) | Spanish (*tú*) |
|---|---|---|
| Today, To do | Vandaag, Te doen | Hoy, Pendiente |
| Transactions | Transacties | Movimientos |
| Wealth, Reports, Settings | Vermogen, Overzichten, Instellingen | Patrimonio, Informes, Ajustes |
| Private free to spend | Privé vrij te besteden | Disponible personal |
| Business available | Zakelijk beschikbaar | Disponible del negocio |
| Scope (private, business) | privé of zakelijk; "de andere kant" | ámbito (personal, negocio) |
| Fixed cost, bill | vaste last, rekening | gasto fijo, recibo |
| Reservation | reservering | reserva |
| Advance | voorschot, voorgeschoten | adelanto |
| Transfer | overboeking | traspaso |
| Forecast | vooruitblik | previsión |
| Runway | buffer | colchón |
| Budget, savings goal | budget, spaardoel | presupuesto, objetivo de ahorro |
| Currency | munt | moneda |
| Notification | melding | aviso |

## To add a language

A constant in `Language` with its signs, a `messages_<code>.properties` with every key, a line `language.option.<code>` in every file, and the date
forms in `DateText` when they are not "day month year". The guards name what is missing.
