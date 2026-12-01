# 150: recognise transfers right after an account changes or a restore

Transfer recognition (`TransferService.recognise()`, #96, #149) used to run after a sync, an import, at start-up and after the
own-IBAN list changed. It now also runs right after an account is added or edited (`POST /accounts`, `POST /accounts/{id}`) and after
a web restore or undo (`POST /settings/backup/restore/{token}`, `POST /settings/backup/undo`).

- **In the controllers, after the commit.** `AccountService.add/update` are `@Transactional`: a call inside them would join the
  account's transaction, and a failure would undo the owner's edit. The same pattern as `OwnIbanService`.
- **Always, not only when the IBAN or scope changed.** `recognise()` is idempotent and writes only what differs; scope decides a
  transfer as much as the IBAN does. A refused form or a refused restore recognises nothing.
- **A failure never fails the action.** `TransferService.recogniseAfterChange()` catches `RuntimeException` and logs the exception class
  only (hard rule 11); the account stays saved, the restore stays done, and the next sync, import or start-up catches up.
- **The catch lives in `TransferService`, not in the controllers.** `GuardTest.theBackupCodeNeverLogsAndOnlyTheCommandLinePrints`
  forbids a logger in `SettingsController` (the spec assumed it only covered `finances.backup`); the guard is unchanged.
- **Not covered:** bank linking (a sync follows and recognises), archive/unarchive (recognition already includes archived accounts),
  and the command-line restore (the service is stopped, start-up recognises). Hand choices are untouched (hard rule 10).
- Runs on the request thread, so the next page already shows the result. If #145 (categorise after a restore) lands too, recognition
  comes after any re-derive of clean fields and before categorising, as at start-up.
