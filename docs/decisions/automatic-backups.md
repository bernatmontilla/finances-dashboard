# Backups the app makes by itself

Until now a scheduled copy needed a cron job. The app now writes one every week (or every day), keeps the newest few and says so when it cannot.

- **On by default**: every week, the newest 4, in `backups` in the data folder. A backup only helps when it was made before it was needed, so it does not
  wait for a choice. That folder protects against a mistake or a bad restore, not against a broken disk: the settings page says so as long as the
  copies are on the disk of the data.
- **The same file as a manual backup** (`BackupService.backupTo`): one format, one restore. It is read back and compared with its own checksum before
  anything old is deleted. Secrets are not in it, as before.
- **A copy that does not read back is deleted again**, so it neither counts as one nor pushes a good one out. The new copy itself is never pruned, and a
  copy with a time in the future (a clock that was wrong once) does not count as the last one. Without room for a whole database no copy is started.
- **When**: as the last part of the daily run (`AfterDailyRun`), so it holds what the banks sent that night and no second timer is needed. It runs also
  when `finances.sync.enabled` is off. Due is counted in the owner's days, not in hours.
- **What is deleted**: only files named `finances-automatic-backup-<UTC time>.zip` beyond the number to keep, only after a new one was made. A manual or
  command-line backup has another name and is never touched, so "the application never deletes your backups" stays true for those.
- **An own folder is never created.** If its disk is not connected the folder is missing and the copy fails, instead of landing on the main disk. A folder on
  the disk is therefore better than its mount point; the hint says so. The data folder itself, `secrets` and `tmp` (emptied at every start) are refused, and so are
  `/tmp` and `/var/tmp`: the service has its own, which goes when it stops. A copy is made at once after the folder changed, to show that it works.
- **Failure is loud**: the settings page says why, *Today* has an item in *What needs you*, and a notification goes out once until a copy is made again.
  The same item appears when nothing was made for three times the interval, which is what a machine that is off at that hour looks like. No
  path is logged, and a notification names none.
- **After a restore or its undo** the larger number of copies to keep stays, because an older plan would delete some just when they may be needed, and an
  old failure is forgotten. `BackupService` does it, so it holds on the command line too.
- **A network folder that hangs** holds up the daily run behind it: the next run waits until the folder answers. Out-of-date marks and a missing copy on
  *Today* show it. A thread of its own was not worth it for one owner.
- **Restore from the list** goes through the same check and the same word as an upload. Only a name from the list is accepted.
- The plan (`backup_every`, `backup_keep`, `backup_folder`) is stored with the other choices and exported in `automation_settings.csv`. How the last ones
  went (`automatic_backup_state`) is a note of the app and is not exported.
- **Left out**: encryption, and sending a copy to another machine or a cloud service (nothing leaves the machine, hard rule 7). A folder that another
  program synchronises does that.
