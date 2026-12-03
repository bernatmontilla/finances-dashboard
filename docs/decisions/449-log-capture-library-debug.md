# 449: log capture leaves out library DEBUG lines

## The failure

`CategoryServiceTest.onlyACountIsLoggedWhenRowsAreSetBackAndNothingWhenNoneAre` failed the CI build of two unrelated PRs
within an hour (a re-run passed both). It forbids the tokens `SecretShop`, `secretwords`, `NL80SHOP`, `Groceries`, `987`
and `G1` in the log; the failure said only `987` was found.

## Cause (read from the CI log)

`LogCapture` (#324) kept every event of the opening thread, from any logger, at DEBUG. Plain unit tests have no
`logback-test.xml`, so logback's default (root DEBUG) applies and the capture holds Spring JDBC's own DEBUG lines
(`Executing prepared SQL statement`, `Acquired Connection [org.sqlite.jdbc4.JDBC4Connection@<hash>]`, Flyway lines with
`/tmp/junit-<random digits>/finances.db`). Those carry random hex hashes and random digits, so a three-character token
such as `987` appears by chance. No amount was logged.

## The fix

`LogCapture` keeps an event when it was logged

- by `finances` or `finances.*`, on any thread, at every level (unchanged), or
- on the thread that opened the capture, from any other logger, at INFO and above only.

Spring Boot logs at INFO in production, so library DEBUG and TRACE lines never exist there and checking them proves
nothing about what the application writes. The app's own DEBUG lines are still checked.

- Filter in the capture, not a `logback-test.xml`: that file would also replace Spring Boot's logging setup in every
  context test.
- `CategoryServiceTest` and the other log tests are unchanged (hard rule 3); `987` stays.

## What changed in tests (spec changes the behaviour, rule 3)

`LogCaptureTest.aDebugLineOfALibraryOnTheOwnThreadIsCaptured` asserted the old behaviour. It is replaced by
`aDebugLineOfALibraryOnTheOwnThreadIsNotCaptured`, plus `anInfoLineOfALibraryOnTheOwnThreadIsCaptured` and
`aDebugLineOfTheApplicationOnTheOwnThreadIsCaptured`. `nothingBeforeOpeningOrAfterClosingIsCaptured` now logs its library
lines at INFO so it still tests the time window.

## Accepted difference

The transaction manager's DEBUG rollback line on the test's own thread is no longer captured. The own review found that
`TransactionServiceTest.noAmountIbanOrCounterpartyIsWrittenToTheLogDuringABatch` then had nothing left to capture: it builds
its services by hand, so no `finances.*` line fired and its "the log was captured" check failed. The test now sets
`rules_checked = 1` and re-delivers a row with a changed description, so `TransactionService` logs its own INFO count line
("Set N transactions back for the category rules"). Only those lines were added; every assertion is unchanged. A library
WARN or ERROR (for example a logged exception) is still captured and checked.

No `src/main` change, no new dependency.
