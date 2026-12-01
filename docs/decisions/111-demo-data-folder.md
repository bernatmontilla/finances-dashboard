# 111: a demo data folder for screenshots

**Decision.** `bash scripts/dev/demo.sh [port]` starts the app on a new, empty, temporary data folder filled with the fictional
set of AGENTS.md. The ui-checker and the owner look at every page with content without any real data (hard rule 1).

**Why test scope.** The code is `src/test/java/finances/dev` (`DemoApplication`, `DemoData`), started with the
`spring-boot-maven-plugin`'s `test-run` goal that `pom.xml` already has. No new dependency, nothing in `src/main`, so the released
`finances-dashboard.jar` cannot fill a database with demo data. The script compiles first (`test-compile`), so it needs the same JDK 25
as the build, and a first run needs the Maven dependencies (it is not an offline tool).

**The folder is always new.**
- `demo.sh` makes it with `mktemp -d`, never takes one as an argument and deletes it on exit (`trap`; Ctrl-C was tried).
- `DemoApplication` refuses (exit code 1, and the folder is not touched) when the folder holds anything, so it can never fill or open an
  installation, even when started without the script. `DemoDataTest` runs it in a process of its own to prove both.
- Everything the app is told is a command-line argument, which beats the environment; `demo.sh` also unsets `FINANCES_*`,
  `SPRING_APPLICATION_JSON` and `SPRING_CONFIG_*`. The test starts it with `FINANCES_DATA_DIR` pointing at another folder and checks that
  folder's listing and contents afterwards.

**Nothing leaves the machine (hard rule 7).** The sync is off, the Enable Banking base URL is a closed local port, and the after-tax
source is `FakeAfterTaxSource` (reused as it is) on a local port. The demo writes a fictional token to `secrets/after-tax-token` of its
own new folder, after the emptiness check, because the client sends none without one.

**Data goes in through the services** that own each table (docs/gotchas.md), never through SQL or the web layer: accounts and balances,
`TransactionService.deliver`, `CategoryService` (rules on the starter categories, which migration 15 already created; the insurance rows
stay uncategorised so the review inbox has rows), fixed costs, `FixedCostProposalService.detect()`, income, reservations,
`TransferService.recognise()`. Dates are counted back from the clock, always in the past, so a monthly run holds on any day.
Counterparties are only those of the AGENTS.md table; the three counterparties that have an IBAN there are the only ones that carry one,
because detection groups on the IBAN first and shared IBANs would merge different counterparties.

**Not done** (filed as issues): a fake Enable Banking consent, a private-expenses source fake, keeping the folder or fixed scenarios,
automatic screenshots.
