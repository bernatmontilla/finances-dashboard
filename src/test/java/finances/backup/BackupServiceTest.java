package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.backup.BackupException.Reason;
import finances.data.NewestMigration;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/** Backup and restore on real SQLite files, without the web layer. Fictional data only. */
class BackupServiceTest {

    @TempDir
    Path temp;

    private Path folder(String name) throws IOException {
        return Files.createDirectories(temp.resolve(name));
    }

    private static BackupService service(Path folder) {
        return new BackupService(folder, new DatabaseGate(), "1.2.3", BackupFixtures.CLOCK);
    }

    private static Path backup(Path folder, Path file) {
        return service(folder).backupTo(file);
    }

    private static String content(Path folder) {
        return BackupFixtures.open(folder).content();
    }

    private static void assertNothingStaged(Path folder) throws IOException {
        Path scratch = folder.resolve("tmp");
        if (Files.isDirectory(scratch)) {
            try (Stream<Path> files = Files.list(scratch)) {
                assertThat(files.map(p -> p.getFileName().toString()).toList()).as("scratch folder is empty").isEmpty();
            }
        }
    }

    // ----- the round trip

    @Test
    void backupWipeRestoreBringsEverythingBackIncludingTheNote() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        String before = original.content();
        assertThat(before).contains(BackupFixtures.NOTE).contains("Corner Grocery").contains("NL51XMPL0000000001")
                .contains("counterparty=corner grocery").contains("transaction_category: {transaction_id=")
                .contains("transaction_split: {transaction_id=").contains("note=Fruit and bread")
                .contains("transfer_choice: {transaction_id=").contains("choice=not_transfer").contains("choice=transfer,")
                .contains("transfer_rejection: {out_transaction_id=");
        Path file = backup(folder, temp.resolve("backup.zip"));
        assertThat(file).exists();

        BackupFixtures.wipe(folder);
        assertThat(folder.resolve("finances.db")).doesNotExist();

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.backup()).isEqualTo(new Summary(4, 5, 5));
        assertThat(plan.current()).isEqualTo(Summary.EMPTY);
        service.restore(plan.token(), "restore");

        assertThat(content(folder)).isEqualTo(before);
        assertThat(BackupFixtures.open(folder).transactions.all(0).items()).anySatisfy(t -> assertThat(t.note()).isEqualTo(BackupFixtures.NOTE));
        assertNothingStaged(folder);
        assertThat(folder.resolve("finances.previous.db")).doesNotExist();
        assertThat(Files.list(folder).map(p -> p.getFileName().toString()).filter(n -> n.endsWith("-wal") || n.endsWith("-shm")).toList())
                .isEmpty();
    }

    /** The theme (issue #305) is owner-entered data: a backup keeps it, a restore brings it back over a later choice. */
    @Test
    void theThemeTravelsInABackupAndARestoreBringsItBack() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        new finances.settings.ThemeService(live.jdbc, BackupFixtures.CLOCK).set(finances.settings.Theme.DARK);
        Path file = backup(folder, temp.resolve("theme.zip"));
        new finances.settings.ThemeService(live.jdbc, BackupFixtures.CLOCK).set(finances.settings.Theme.LIGHT);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(new finances.settings.ThemeService(restored.jdbc, BackupFixtures.CLOCK).current()).isEqualTo(finances.settings.Theme.DARK);
    }

    /** The chosen name of the built-in income source (issue #623) is owner-entered data: a backup keeps it, a restore brings it back over a later change. */
    @Test
    void theChosenNameOfThePaidByTheBusinessSourceTravelsInABackupAndARestoreBringsItBack() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        finances.accounts.IncomeService income = new finances.accounts.IncomeService(live.jdbc, BackupFixtures.CLOCK, live.accounts, live.transactions);
        income.ensureBusinessPaidSource();
        income.renameBuiltIn(income.sources().getFirst().id(), "Company card");
        Path file = backup(folder, temp.resolve("business-paid-name.zip"));
        income.renameBuiltIn(income.sources().getFirst().id(), "Another name");

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        finances.accounts.IncomeService after = new finances.accounts.IncomeService(restored.jdbc, BackupFixtures.CLOCK, restored.accounts, restored.transactions);
        assertThat(after.sources().getFirst().name()).isEqualTo("Company card");
        after.remove(after.sources().getFirst().id());
        after.ensureBusinessPaidSource();
        assertThat(after.sources().getFirst().name()).isEqualTo("Company card");
    }

    /** The inbox start date (issue #309) is owner-entered data: a backup keeps it, a restore brings it back over a later change. */
    @Test
    void theInboxStartDateTravelsInABackupAndARestoreBringsItBack() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        new finances.categories.InboxStartService(live.jdbc, BackupFixtures.CLOCK).set(java.time.LocalDate.of(2026, 1, 1));
        Path file = backup(folder, temp.resolve("inbox-start.zip"));
        new finances.categories.InboxStartService(live.jdbc, BackupFixtures.CLOCK).set(java.time.LocalDate.of(2026, 5, 1));

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(new finances.categories.InboxStartService(restored.jdbc, BackupFixtures.CLOCK).start()).isEqualTo(java.time.LocalDate.of(2026, 1, 1));
    }

    /** The notification switches and the include flag (issue #318) are owner-entered data: a backup keeps them, a restore brings them back over a later change. */
    @Test
    void theNotificationSwitchesAndTheIncludeFlagTravelInABackupAndARestoreBringsThemBack() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        live.jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values ('budget_passed', 0, '2026-06-02T10:00:00Z')").update();
        Path file = backup(folder, temp.resolve("notifications.zip"));
        live.jdbc.sql("update notification_settings set include_amounts_and_names = 0, changed_at = '2026-06-10T10:00:00Z' where id = 1").update();
        live.jdbc.sql("delete from notification_switches").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.jdbc.sql("select kind || ':' || enabled from notification_switches").query(String.class).list()).containsExactly("budget_passed:0");
    }

    /** A backup made before the notification channel existed (database version 33) still restores and gets the settings row with the switch off. */
    @Test
    void aBackupFromBeforeTheNotificationChannelRestoresWithTheSwitchOff() throws Exception {
        Path old = folder("old33");
        BackupFixtures older = BackupFixtures.openOlder(old, "33");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("v33.zip"));

        Path fresh = folder("fresh33");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("33");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(restored.count("notification_settings")).isEqualTo(1);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isZero();
        assertThat(restored.count("notification_switches")).isZero();
    }

    /** The free-to-spend threshold (issue #320) is owner-entered data: a backup keeps it and a restore brings it back over a later change. */
    @Test
    void theFreeToSpendThresholdTravelsInABackupAndARestoreBringsItBack() throws Exception {
        Path folder = folder("threshold");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.jdbc.sql("update notification_settings set free_to_spend_below_cents = 2500, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(folder, temp.resolve("threshold.zip"));
        live.jdbc.sql("update notification_settings set free_to_spend_below_cents = 0 where id = 1").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(2500L);
    }

    /** A backup made before the money-warning notifications existed (database version 34) still restores, with the threshold at zero. */
    @Test
    void aBackupFromBeforeTheMoneyWarningNotificationsRestoresWithTheThresholdAtZero() throws Exception {
        Path old = folder("old34");
        BackupFixtures older = BackupFixtures.openOlder(old, "34");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(old, temp.resolve("v34.zip"));

        Path fresh = folder("fresh34");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("34");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isZero();
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.count("notification_episodes")).isZero();
    }

    /** A backup made before the fixed-cost and goal notifications existed (database version 35) still restores, with no goal episodes (issue #321). */
    @Test
    void aBackupFromBeforeTheGoalNotificationsRestoresWithNoGoalEpisodes() throws Exception {
        Path old = folder("old35");
        BackupFixtures older = BackupFixtures.openOlder(old, "35");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(old, temp.resolve("v35.zip"));

        Path fresh = folder("fresh35");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("35");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.count("notification_goal_episodes")).isZero();
    }

    /** A backup made before the weekly digest existed (database version 36) still restores, with the digest on Sunday at 19:00 (issue #322). */
    @Test
    void aBackupFromBeforeTheWeeklyDigestRestoresWithSundayEvening() throws Exception {
        Path old = folder("old36");
        BackupFixtures older = BackupFixtures.openOlder(old, "36");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(old, temp.resolve("v36.zip"));

        Path fresh = folder("fresh36");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("36");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.jdbc.sql("select digest_day from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(7);
        assertThat(restored.jdbc.sql("select digest_time from notification_settings where id = 1").query(String.class).single()).isEqualTo("19:00");
    }

    /** A backup made before the business-fixed-costs source existed (database version 37) still restores and ends at the newest version, with no costs (issue #175). */
    @Test
    void aBackupFromBeforeTheBusinessFixedCostsSourceRestoresWithAnEmptyList() throws Exception {
        Path old = folder("old37");
        BackupFixtures older = BackupFixtures.openOlder(old, "37");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(old, temp.resolve("v37.zip"));

        Path fresh = folder("fresh37");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("37");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.count("business_fixed_cost")).isZero();
        assertThat(restored.count("business_fixed_costs_fetch")).isZero();
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
    }

    /** A backup made before advances existed (database version 38) still restores and gets two empty advance tables (issue #156). */
    @Test
    void aBackupFromBeforeAdvancesRestoresWithEmptyAdvanceTables() throws Exception {
        Path old = folder("old38");
        BackupFixtures older = BackupFixtures.openOlder(old, "38");
        older.fill();
        Path file = backup(old, temp.resolve("v38.zip"));

        Path fresh = folder("fresh38");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("38");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("split_advance")).isZero();
        assertThat(restored.count("advance_settlement")).isZero();
        assertThat(restored.count("transaction_split_part")).isEqualTo(2);
    }

    /** A backup made before the daily Business available history existed (database version 50) still restores, with an empty table (issue #276). */
    @Test
    void aBackupFromBeforeTheBusinessAvailableHistoryRestoresWithAnEmptyTable() throws Exception {
        Path old = folder("old50");
        BackupFixtures older = BackupFixtures.openOlder(old, "50");
        older.fill();
        Path file = backup(old, temp.resolve("v50.zip"));

        Path fresh = folder("fresh50");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("50");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("business_available_day")).isZero();
        assertThat(restored.count("account")).isEqualTo(4);
    }

    /** A backup made before the daily Private free to spend history existed (database version 57) still restores, with an empty table (issue #601). */
    @Test
    void aBackupFromBeforeThePrivateFreeToSpendHistoryRestoresWithAnEmptyTable() throws Exception {
        Path old = folder("old57");
        BackupFixtures older = BackupFixtures.openOlder(old, "57");
        older.fill();
        Path file = backup(old, temp.resolve("v57.zip"));

        Path fresh = folder("fresh57");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("57");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("private_free_day")).isZero();
        assertThat(restored.count("account")).isEqualTo(4);
    }

    /** A backup made before parts without a category existed (database version 42) still restores and gets an empty table (issue #258). */
    @Test
    void aBackupFromBeforeNoCategoryPartsRestoresWithAnEmptyTable() throws Exception {
        Path old = folder("old42");
        BackupFixtures older = BackupFixtures.openOlder(old, "42");
        older.fill();
        Path file = backup(old, temp.resolve("v42.zip"));

        Path fresh = folder("fresh42");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("42");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("split_no_category_part")).isZero();
        assertThat(restored.count("split_advance")).isEqualTo(2);
    }

    /** Parts of a split without a category are owner-entered data: a restore brings them back exactly, over a later change (issue #258). */
    @Test
    void noCategoryPartsTravelInABackupByteForByte() throws Exception {
        Path folder = folder("nocategory");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        String before = live.content();
        assertThat(before).contains("split_no_category_part: ", "Cash");
        assertThat(live.count("split_no_category_part")).isEqualTo(2);
        Path file = backup(folder, temp.resolve("nocategory.zip"));
        live.jdbc.sql("delete from split_no_category_part").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.content()).isEqualTo(before);
        assertThat(restored.count("split_no_category_part")).isEqualTo(2);
    }

    /** Advances and what was paid back of them are owner-entered data: a restore brings them back exactly, over a later change (issue #156). */
    @Test
    void advancesAndTheirSettlementsTravelInABackupByteForByte() throws Exception {
        Path folder = folder("advances");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        String before = live.content();
        assertThat(before).contains("Robin Example", "Alex Sample", "Coffee for two");
        assertThat(live.count("split_advance")).isEqualTo(2);
        assertThat(live.count("advance_settlement")).isEqualTo(1);
        Path file = backup(folder, temp.resolve("advances.zip"));
        live.jdbc.sql("delete from advance_settlement").update();
        live.jdbc.sql("update split_advance set person = 'Someone Else' where id = 2").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.content()).isEqualTo(before);
        assertThat(restored.count("advance_settlement")).isEqualTo(1);
    }

    /** A backup made before the Business available notification existed (database version 39) still restores, with its threshold at zero (issue #439). */
    @Test
    void aBackupFromBeforeTheBusinessAvailableNotificationRestoresWithTheThresholdAtZero() throws Exception {
        Path old = folder("old39");
        BackupFixtures older = BackupFixtures.openOlder(old, "39");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, free_to_spend_below_cents = 2500 where id = 1").update();
        Path file = backup(old, temp.resolve("v39.zip"));

        Path fresh = folder("fresh39");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("39");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select business_available_below_cents from notification_settings where id = 1").query(Long.class).single()).isZero();
        assertThat(restored.jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(2500L);
    }

    /** The Business available threshold is owner-entered data: a backup keeps it and a restore brings it back over a later change (issue #439). */
    @Test
    void theBusinessAvailableThresholdTravelsInABackup() throws Exception {
        Path folder = folder("businessThreshold");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.jdbc.sql("update notification_settings set business_available_below_cents = 7500 where id = 1").update();
        Path file = backup(folder, temp.resolve("businessThreshold.zip"));
        live.jdbc.sql("update notification_settings set business_available_below_cents = 0 where id = 1").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select business_available_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(7500L);
    }

    /** A backup made before debts could be linked to transactions (database version 38) still restores and ends at the newest version, with no lender and no link (issue #287). */
    @Test
    void aBackupFromBeforeLinkedDebtPaymentsRestoresWithNoLenderAndNoLink() throws Exception {
        Path old = folder("old38debts");
        BackupFixtures older = BackupFixtures.openOlder(old, "38");
        older.jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-06-01T10:00:00Z' where id = 1").update();
        Path file = backup(old, temp.resolve("v38debts.zip"));

        Path fresh = folder("fresh38debts");
        BackupService service = service(fresh);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(restored.count("debt_lender")).isZero();
        assertThat(restored.count("debt_link")).isZero();
        assertThat(restored.count("debt_link_rejection")).isZero();
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
    }

    /** The weekly digest's day and time are owner-entered data: a backup keeps them and a restore brings them back over a later change. */
    @Test
    void theDigestDayAndTimeTravelInABackup() throws Exception {
        Path folder = folder("digest");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.jdbc.sql("update notification_settings set digest_day = 3, digest_time = '08:00' where id = 1").update();
        Path file = backup(folder, temp.resolve("digest.zip"));
        live.jdbc.sql("update notification_settings set digest_day = 7, digest_time = '19:00' where id = 1").update();

        BackupService service = service(folder);
        service.restore(service.stage(file).token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select digest_day from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(3);
        assertThat(restored.jdbc.sql("select digest_time from notification_settings where id = 1").query(String.class).single()).isEqualTo("08:00");
    }

    /** A backup made before the inbox start date existed (database version 32) still restores and gets a start date. */
    @Test
    void aBackupFromBeforeTheInboxStartDateRestoresAndGetsTheDefault() throws Exception {
        Path old = folder("old32");
        BackupFixtures older = BackupFixtures.openOlder(old, "32");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("v32.zip"));

        Path fresh = folder("fresh32");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("32");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(new finances.categories.InboxStartService(restored.jdbc, BackupFixtures.CLOCK).stored().changedAt()).isNull();
        assertThat(restored.count("review_inbox_start")).isEqualTo(1);
    }

    /** A backup made before the theme existed (database version 30) still restores and the pages follow the system. */
    @Test
    void aBackupFromBeforeTheThemeRestoresAndFollowsTheSystem() throws Exception {
        Path old = folder("old");
        BackupFixtures older = BackupFixtures.openOlder(old, "30");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("v30.zip"));

        Path fresh = folder("fresh");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("30");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(new finances.settings.ThemeService(restored.jdbc, BackupFixtures.CLOCK).stored())
                .isEqualTo(new finances.settings.ThemeService.Stored(finances.settings.Theme.SYSTEM, null));
    }

    @Test
    void restoringTheBackupThatWasJustMadeChangesNothingVisibleAndDuplicatesNothing() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        String before = live.content();
        Path file = backup(folder, temp.resolve("backup.zip"));

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.current()).isEqualTo(plan.backup());
        service.restore(plan.token(), "RESTORE");

        BackupFixtures after = BackupFixtures.open(folder);
        assertThat(after.content()).isEqualTo(before);
        assertThat(after.count("transactions")).isEqualTo(5);
        // Delivering the same transactions again still adds nothing.
        assertThat(after.transactions.deliver(1, finances.accounts.Source.CSV, List.of(
                BackupFixtures.booked(java.time.LocalDate.of(2026, 6, 3), -1234, "Corner Grocery", "Groceries", "REF-1"))).added()).isZero();
    }

    @Test
    void theBackupHoldsAManifestAndNoSecretFile() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Files.writeString(folder.resolve("enablebanking.key"), "not-a-real-key");
        Path file = backup(folder, temp.resolve("backup.zip"));

        try (ZipFile zip = new ZipFile(file.toFile())) {
            assertThat(zip.stream().map(ZipEntry::getName).toList()).containsExactly("manifest.properties", "finances.db");
            String manifest = new String(zip.getInputStream(zip.getEntry("manifest.properties")).readAllBytes(), StandardCharsets.UTF_8);
            assertThat(manifest).contains("format=finances-backup").contains("formatVersion=1").contains("applicationVersion=1.2.3")
                    .contains("schemaVersion=" + NewestMigration.version()).contains("createdAt=2026-06-15T10\\:00\\:00Z").contains("databaseSha256=");
        }
        assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)).as("no secret in the file").doesNotContain("not-a-real-key");
        assertNothingStaged(folder);
    }

    @Test
    void aBackupOfAnOlderDatabaseRestoresAndIsBroughtUpToDate() throws Exception {
        Path old = folder("old");
        BackupFixtures older = BackupFixtures.openOlder(old, "2");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("old.zip"));

        Path fresh = folder("fresh");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("2");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(restored.count("transactions")).isZero(); // the table exists: V3 was applied by the restore
    }

    @Test
    void aBackupOfVersion49RestoresToTheNewestSchemaWithItsRulesIntactAndTheHintEmpty() throws Exception {
        Path old = folder("v49");
        BackupFixtures older = BackupFixtures.openOlder(old, "49");
        older.jdbc.sql("insert into category_rule (position, counterparty, category_id, updated_at) values (1, 'corner grocery', "
                + "(select id from category where name = 'Groceries'), '2026-06-06T10:00:00Z')").update();
        Path file = backup(old, temp.resolve("v49.zip"));

        Path fresh = folder("fresh49");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("49");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.jdbc.sql("select counterparty || '|' || coalesce(category_hint, '-') from category_rule").query(String.class).list())
                .containsExactly("corner grocery|-");
    }

    @Test
    void aBackupWhileSomethingIsWritingIsConsistent() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        AtomicBoolean stop = new AtomicBoolean();
        List<Throwable> writerFailures = new ArrayList<>();
        Thread writer = new Thread(() -> {
            try (Connection connection = live.dataSource.getConnection()) {
                connection.setAutoCommit(false);
                int i = 0;
                while (!stop.get()) {
                    // Two rows that belong together, in one transaction: a snapshot holds both or neither.
                    for (int pair = 0; pair < 2; pair++) {
                        try (var insert = connection.prepareStatement(
                                "insert into balance (account_id, amount_cents, balance_date, entered_at) values (1, ?, '2026-06-01', 'x')")) {
                            insert.setLong(1, 1000 + i);
                            insert.executeUpdate();
                        }
                    }
                    connection.commit();
                    i++;
                }
            } catch (Exception e) {
                writerFailures.add(e);
            }
        });
        writer.start();
        try {
            for (int i = 0; i < 8; i++) {
                Path file = temp.resolve("b" + i + ".zip");
                backup(folder, file);
                Path check = folder("check" + i);
                BackupService service = service(check);
                service.restore(service.stage(file).token(), "RESTORE");
                assertThat(BackupFixtures.open(check).count("balance") % 2).as("pairs are never torn").isEqualTo(1); // 5 filled + pairs
            }
        } finally {
            stop.set(true);
            writer.join();
        }
        assertThat(writerFailures).isEmpty();
    }

    // ----- undo

    @Test
    void undoingARestorePutsTheOldDatabaseBackAndCanBeUndoneItself() throws Exception {
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        String atBackup = live.content();
        live.accounts.addManual("Added after the backup", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "");
        String later = BackupFixtures.open(folder).content();
        assertThat(later).isNotEqualTo(atBackup);

        BackupService service = service(folder);
        assertThat(service.hasPrevious()).isFalse();
        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOTHING_TO_UNDO));

        service.restore(service.stage(file).token(), "RESTORE");
        assertThat(content(folder)).isEqualTo(atBackup);
        assertThat(service.hasPrevious()).isTrue();

        assertThatThrownBy(() -> service.undoRestore("yes")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_CONFIRMED));
        service.undoRestore("undo");
        assertThat(content(folder)).isEqualTo(later);

        // The restore that was undone is itself kept, so going forward again works.
        assertThat(service.hasPrevious()).isTrue();
        service.undoRestore("UNDO");
        assertThat(content(folder)).isEqualTo(atBackup);
        assertNothingStaged(folder);
    }

    // ----- refusals change nothing

    private void assertRefused(Path folder, Path file, Reason reason) throws Exception {
        String before = content(folder);
        BackupService service = service(folder);
        assertThatThrownBy(() -> service.stage(file)).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
        assertThat(content(folder)).isEqualTo(before);
        assertThat(service.hasPrevious()).isFalse();
        assertNothingStaged(folder);
    }

    @Test
    void aTruncatedFileIsRefusedAndNothingChanges() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path whole = backup(folder, temp.resolve("backup.zip"));
        byte[] bytes = Files.readAllBytes(whole);
        for (int keep : new int[] {bytes.length / 2, bytes.length - 10, 40}) {
            Path cut = temp.resolve("cut" + keep + ".zip");
            Files.write(cut, java.util.Arrays.copyOf(bytes, keep));
            assertRefused(folder, cut, Reason.DAMAGED);
        }
    }

    @Test
    void aFileThatIsNotABackupIsRefused() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path text = Files.writeString(temp.resolve("notes.txt"), "just some text, not a backup");
        Path empty = Files.createFile(temp.resolve("empty.zip"));
        Path someZip = zip("other.zip", entry("readme.txt", "hello".getBytes(StandardCharsets.UTF_8)));
        Path foreignManifest = zip("foreign.zip", entry("manifest.properties", "format=something-else\nformatVersion=1\n".getBytes(StandardCharsets.UTF_8)));
        Path database = temp.resolve("plain.db");
        Files.copy(folder.resolve("finances.db"), database);
        for (Path file : List.of(text, empty, someZip, foreignManifest, database)) {
            assertRefused(folder, file, Reason.NOT_A_BACKUP);
        }
    }

    @Test
    void aBackupWithANewerFormatVersionIsRefusedWithAClearMessage() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        Path newer = rewriteManifest(file, "newer.zip", text -> text.replace("formatVersion=1", "formatVersion=2"));
        assertRefused(folder, newer, Reason.NEWER_FORMAT);
        assertThatThrownBy(() -> service(folder).stage(newer)).hasMessageContaining("newer version");
    }

    @Test
    void aBackupOfANewerDatabaseIsRefused() throws Exception {
        Path other = folder("other");
        BackupFixtures future = BackupFixtures.open(other).fill();
        future.jdbc.sql("insert into flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success)"
                + " values (99, '99', 'future', 'SQL', 'V99__future.sql', 1, 'x', 'now', 1, 1)").update();
        Path file = backup(other, temp.resolve("future.zip"));

        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        assertRefused(folder, file, Reason.NEWER_SCHEMA);
    }

    @Test
    void aDamagedDatabaseInsideIsRefusedByItsChecksum() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        byte[] database;
        String manifest;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            database = zip.getInputStream(zip.getEntry("finances.db")).readAllBytes();
            manifest = new String(zip.getInputStream(zip.getEntry("manifest.properties")).readAllBytes(), StandardCharsets.UTF_8);
        }
        database[database.length / 2] ^= 0x55;
        Path damaged = zip("damaged.zip", entry("manifest.properties", manifest.getBytes(StandardCharsets.UTF_8)), entry("finances.db", database));
        assertRefused(folder, damaged, Reason.DAMAGED);

        // The same size and the right checksum, but not a database SQLite accepts.
        Path garbage = zip("garbage.zip", entry("manifest.properties", manifest.getBytes(StandardCharsets.UTF_8)),
                entry("finances.db", new byte[database.length]));
        assertRefused(folder, garbage, Reason.DAMAGED);
    }

    @Test
    void aRestoreThatCannotBeMigratedLeavesTheRunningDatabaseUntouched() throws Exception {
        Path other = folder("other");
        BackupFixtures broken = BackupFixtures.open(other).fill();
        // A migration history that no longer matches the migrations of this application.
        broken.jdbc.sql("update flyway_schema_history set checksum = 12345 where version = '3'").update();
        Path file = backup(other, temp.resolve("broken.zip"));

        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.accounts.addManual("Only here", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "");
        String before = BackupFixtures.open(folder).content();

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.MIGRATION_FAILED));

        assertThat(content(folder)).isEqualTo(before);
        assertThat(service.hasPrevious()).isFalse();
        assertThat(Files.list(folder).map(p -> p.getFileName().toString()).filter(n -> !n.equals("tmp") && !n.startsWith("finances.db")).toList())
                .as("no stray file next to the database").isEmpty();
    }

    @Test
    void aDatabaseLeftAsideByAnEarlierRestoreIsNeverOverwritten() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        Files.writeString(folder.resolve("finances.replaced.db"), "the only copy of somebody's data");
        String before = content(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.LEFTOVER));
        assertThat(Files.readString(folder.resolve("finances.replaced.db"))).isEqualTo("the only copy of somebody's data");
        assertThat(content(folder)).isEqualTo(before);

        Files.copy(folder.resolve("finances.db"), folder.resolve("finances.previous.db"));
        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.LEFTOVER));
        assertThat(Files.readString(folder.resolve("finances.replaced.db"))).isEqualTo("the only copy of somebody's data");
    }

    @Test
    void anUndoThatCannotBeMigratedKeepsBothDatabasesWhereTheyWere() throws Exception {
        Path other = folder("other");
        BackupFixtures broken = BackupFixtures.open(other).fill();
        broken.jdbc.sql("update flyway_schema_history set checksum = 12345 where version = '3'").update();
        broken.jdbc.sql("pragma wal_checkpoint(truncate)").query().listOfRows();

        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.accounts.addManual("Only here", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "");
        String before = BackupFixtures.open(folder).content();
        Path previous = folder.resolve("finances.previous.db");
        Path backup = backup(other, temp.resolve("broken.zip"));
        // The previous database is one that no longer matches this application's migrations.
        try (ZipFile zip = new ZipFile(backup.toFile())) {
            Files.write(previous, zip.getInputStream(zip.getEntry("finances.db")).readAllBytes());
        }
        byte[] previousBytes = Files.readAllBytes(previous);

        BackupService service = service(folder);
        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.MIGRATION_FAILED));

        assertThat(Files.readAllBytes(previous)).as("the previous database is still there, untouched").isEqualTo(previousBytes);
        assertThat(content(folder)).isEqualTo(before);
        assertThat(folder.resolve("finances.replaced.db")).doesNotExist();
    }

    @Test
    void lookingAtAMissingDatabaseNeverCreatesOne() throws Exception {
        Path folder = folder("empty");
        BackupService service = service(folder);
        assertThat(service.current()).isEqualTo(Summary.EMPTY);
        assertThatThrownBy(service::prepare).isInstanceOf(BackupException.class);
        assertThat(folder.resolve("finances.db")).doesNotExist();
    }

    @Test
    void aRestoreNeedsTheWordAndAKnownUpload() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);

        assertThatThrownBy(() -> service.restore(plan.token(), "")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_CONFIRMED));
        assertThatThrownBy(() -> service.restore(plan.token(), "yes")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_CONFIRMED));
        assertThat(service.staged(plan.token()).manifest()).isEqualTo(plan.manifest());

        for (String token : new String[] {"../../finances", "0".repeat(32), "", "ZZ"}) {
            assertThatThrownBy(() -> service.restore(token, "RESTORE")).isInstanceOfSatisfying(BackupException.class,
                    e -> assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_UPLOAD));
        }
        service.discardStaged(plan.token());
        assertThatThrownBy(() -> service.staged(plan.token())).isInstanceOf(BackupException.class);
        assertNothingStaged(folder);
    }

    @Test
    void aBackupNeedsADatabaseAndNeverOverwritesAFile() throws Exception {
        Path empty = folder("empty");
        assertThatThrownBy(() -> backup(empty, temp.resolve("x.zip"))).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NO_DATABASE));
        assertThat(empty.resolve("finances.db")).as("a backup never creates a database").doesNotExist();

        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path taken = Files.writeString(temp.resolve("taken.zip"), "mine");
        assertThatThrownBy(() -> backup(folder, taken)).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TARGET_EXISTS));
        assertThat(Files.readString(taken)).isEqualTo("mine");
        assertThat(Files.list(temp).map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".part")).toList()).isEmpty();

        Path directory = folder("backups");
        Path made = service(folder).backupTo(directory);
        assertThat(made.getParent()).isEqualTo(directory);
        assertThat(made.getFileName().toString()).isEqualTo("finances-backup-20260615-100000.zip");
        assertThat(Files.getPosixFilePermissions(made)).as("owner only").containsExactlyInAnyOrder(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
        assertNothingStaged(folder);
    }

    // ----- a restore that goes wrong on a full disk (issue #32)

    /** Real disk operations, except the ones {@code failing} names ("move a -> b", "delete a", "space"), which throw as a full disk would. */
    private static final class FlakyDisk implements BackupService.Disk {
        private final java.util.function.Predicate<String> failing;
        private final long space;
        final List<String> seen = new ArrayList<>();

        FlakyDisk(java.util.function.Predicate<String> failing, long space) {
            this.failing = failing;
            this.space = space;
        }

        private void attempt(String what) throws IOException {
            seen.add(what);
            if (failing.test(what)) {
                throw new IOException("No space left on device (test)");
            }
        }

        @Override
        public void move(Path from, Path to, java.nio.file.CopyOption... options) throws IOException {
            attempt("move " + from.getFileName() + " -> " + to.getFileName());
            BackupService.Disk.super.move(from, to, options);
        }

        @Override
        public void deleteIfExists(Path file) throws IOException {
            attempt("delete " + file.getFileName());
            BackupService.Disk.super.deleteIfExists(file);
        }

        @Override
        public long usableSpace(Path folder) {
            return space;
        }
    }

    private static BackupService service(Path folder, BackupService.Disk disk) {
        return new BackupService(folder, new DatabaseGate(), "1.2.3", BackupFixtures.CLOCK, Duration.ofSeconds(5), disk);
    }

    /** A data folder with data of its own and a backup that restores but cannot be migrated. */
    private record Unmigratable(Path folder, Path backup, String before) {
    }

    private Unmigratable unmigratable() throws Exception {
        Path other = folder("other");
        BackupFixtures broken = BackupFixtures.open(other).fill();
        broken.jdbc.sql("update flyway_schema_history set checksum = 12345 where version = '3'").update();
        Path file = backup(other, temp.resolve("broken.zip"));
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.accounts.addManual("Only here", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "");
        return new Unmigratable(folder, file, BackupFixtures.open(folder).content());
    }

    private void assertOldDatabaseInUse(Unmigratable setup, BackupService service) throws Exception {
        assertThat(content(setup.folder())).isEqualTo(setup.before());
        assertThat(service.hasPrevious()).isFalse();
        assertThat(setup.folder().resolve("finances.replaced.db")).doesNotExist();
    }

    /** What a database file holds, read from a copy in a folder of its own. */
    private String contentOfCopy(Path database, String name) throws Exception {
        Path copy = folder(name);
        Files.copy(database, copy.resolve("finances.db"));
        return content(copy);
    }

    private static boolean movedIn(boolean[] flag, String what) {
        if (what.matches("move restore-.* -> finances\\.db") || what.equals("move finances.previous.db -> finances.db")) {
            flag[0] = true;
        }
        return flag[0];
    }

    @Test
    void aFailedMigrationPutsTheOldDatabaseBackEvenWhenTheRestoredFileCouldBeMovedBackNowhere() throws Exception {
        // A restore replaces the half-migrated file with the old database: it never depends on moving it away.
        Unmigratable setup = unmigratable();
        FlakyDisk disk = new FlakyDisk(what -> what.matches("move finances\\.db -> (restore-.*|finances\\.previous\\.db)"), Long.MAX_VALUE);
        BackupService service = service(setup.folder(), disk);
        RestorePlan plan = service.stage(setup.backup());

        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.MIGRATION_FAILED);
            assertThat(e.getCause()).as("the original error is the one reported").isNotInstanceOf(IOException.class);
        });
        assertOldDatabaseInUse(setup, service);
    }

    @Test
    void whenTheSidecarFilesCannotBeDeletedTheOldDatabaseIsNotPutNextToThemButIsKept() throws Exception {
        Unmigratable setup = unmigratable();
        boolean[] movedIn = {false};
        FlakyDisk disk = new FlakyDisk(what -> movedIn(movedIn, what) && what.startsWith("delete finances.db-"), Long.MAX_VALUE);
        BackupService service = service(setup.folder(), disk);
        RestorePlan plan = service.stage(setup.backup());

        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.OLD_DATABASE_ASIDE);
            assertThat(e.getMessage()).doesNotContain("is back in use");
            assertThat(e.getCause()).isNotInstanceOf(IOException.class);
            assertThat(e.getCause().getSuppressed()).extracting(Throwable::getMessage).anyMatch(m -> m.contains("No space left"));
        });
        assertThat(contentOfCopy(setup.folder().resolve("finances.replaced.db"), "kept")).as("nothing was lost").isEqualTo(setup.before());
        assertThat(setup.folder().resolve("finances.db")).as("a database file is still there").isRegularFile();
    }

    @Test
    void whenTheOldDatabaseCannotBePutBackTheMessageSaysSoAndNothingIsDeleted() throws Exception {
        Unmigratable setup = unmigratable();
        FlakyDisk disk = new FlakyDisk(what -> what.equals("move finances.replaced.db -> finances.db"), Long.MAX_VALUE);
        BackupService service = service(setup.folder(), disk);
        RestorePlan plan = service.stage(setup.backup());

        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.OLD_DATABASE_ASIDE);
            assertThat(e.getMessage()).doesNotContain("still in use").doesNotContain("is back in use");
            assertThat(e.getCause()).as("the original error is the cause").isNotInstanceOf(IOException.class);
            assertThat(e.getCause().getSuppressed()).extracting(Throwable::getMessage).anyMatch(m -> m.contains("No space left"));
        });
        assertThat(contentOfCopy(setup.folder().resolve("finances.replaced.db"), "kept")).as("the old database is kept, not deleted").isEqualTo(setup.before());
        assertThat(setup.folder().resolve("finances.db")).isRegularFile();
    }

    /** A data folder with data of its own, and a previous database that cannot be migrated: an undo that fails. */
    private Unmigratable undoThatCannotBeMigrated() throws Exception {
        Path other = folder("other");
        BackupFixtures broken = BackupFixtures.open(other).fill();
        broken.jdbc.sql("update flyway_schema_history set checksum = 12345 where version = '3'").update();
        broken.jdbc.sql("pragma wal_checkpoint(truncate)").query().listOfRows();
        Path folder = folder("data");
        BackupFixtures live = BackupFixtures.open(folder).fill();
        live.accounts.addManual("Only here", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "");
        String before = BackupFixtures.open(folder).content();
        Path backup = backup(other, temp.resolve("broken.zip"));
        try (ZipFile zip = new ZipFile(backup.toFile())) {
            Files.write(folder.resolve("finances.previous.db"), zip.getInputStream(zip.getEntry("finances.db")).readAllBytes());
        }
        return new Unmigratable(folder, backup, before);
    }

    @Test
    void anUndoThatFailsWithAllMovesWorkingKeepsBothDatabases() throws Exception {
        Unmigratable setup = undoThatCannotBeMigrated();
        byte[] previousBytes = Files.readAllBytes(setup.folder().resolve("finances.previous.db"));
        BackupService service = service(setup.folder(), new FlakyDisk(what -> false, Long.MAX_VALUE));

        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.MIGRATION_FAILED));
        assertThat(Files.readAllBytes(setup.folder().resolve("finances.previous.db"))).isEqualTo(previousBytes);
        assertThat(content(setup.folder())).isEqualTo(setup.before());
    }

    @Test
    void anUndoWhoseMigratedFileCannotBeMovedBackNeverOverwritesThePreviousDatabase() throws Exception {
        Unmigratable setup = undoThatCannotBeMigrated();
        byte[] previousBytes = Files.readAllBytes(setup.folder().resolve("finances.previous.db"));
        FlakyDisk disk = new FlakyDisk(what -> what.equals("move finances.db -> finances.previous.db"), Long.MAX_VALUE);
        BackupService service = service(setup.folder(), disk);

        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.OLD_DATABASE_ASIDE);
            assertThat(e.getCause().getSuppressed()).extracting(Throwable::getMessage).anyMatch(m -> m.contains("No space left"));
        });
        // The previous database is still the file in use, and the database that was in use is kept aside.
        assertThat(Files.readAllBytes(setup.folder().resolve("finances.db"))).as("the previous database, untouched").isEqualTo(previousBytes);
        assertThat(contentOfCopy(setup.folder().resolve("finances.replaced.db"), "kept")).isEqualTo(setup.before());
    }

    @Test
    void anUndoWhoseSidecarFilesCannotBeDeletedLosesNeitherDatabase() throws Exception {
        Unmigratable setup = undoThatCannotBeMigrated();
        byte[] previousBytes = Files.readAllBytes(setup.folder().resolve("finances.previous.db"));
        boolean[] movedIn = {false};
        FlakyDisk disk = new FlakyDisk(what -> movedIn(movedIn, what) && what.startsWith("delete finances.db-"), Long.MAX_VALUE);
        BackupService service = service(setup.folder(), disk);

        assertThatThrownBy(() -> service.undoRestore("UNDO")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.OLD_DATABASE_ASIDE));
        assertThat(Files.readAllBytes(setup.folder().resolve("finances.db"))).as("the previous database is back in the file in use").isEqualTo(previousBytes);
        assertThat(contentOfCopy(setup.folder().resolve("finances.replaced.db"), "kept")).isEqualTo(setup.before());
    }

    private long databaseBytesOf(Path backup) throws IOException {
        try (ZipFile zip = new ZipFile(backup.toFile())) {
            return zip.getEntry("finances.db").getSize();
        }
    }

    @Test
    void aBackupThatNeedsMoreRoomThanTheDiskHasIsRefusedBeforeAnythingIsExtracted() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        long bytes = databaseBytesOf(file);
        long needed = bytes + Math.max(BackupService.SPACE_MARGIN, bytes);
        String before = content(folder);

        BackupService tight = service(folder, new FlakyDisk(what -> false, needed - 1));
        assertThatThrownBy(() -> tight.stage(file)).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_ENOUGH_SPACE));
        assertThat(content(folder)).isEqualTo(before);
        assertThat(tight.hasPrevious()).isFalse();
        assertNothingStaged(folder);

        // Exactly enough is enough.
        BackupService enough = service(folder, new FlakyDisk(what -> false, needed));
        RestorePlan plan = enough.stage(file);
        enough.restore(plan.token(), "RESTORE");
        assertThat(content(folder)).isEqualTo(before);
    }

    @Test
    void aFileThatStatesAnAbsurdSizeIsRefusedForWantOfRoomWithoutOverflow() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        Path huge = rewriteManifest(file, "huge.zip", text -> text.replaceAll("databaseBytes=\\d+", "databaseBytes=" + Long.MAX_VALUE));

        BackupService service = service(folder, new FlakyDisk(what -> false, Long.MAX_VALUE - 1));
        assertThatThrownBy(() -> service.stage(huge)).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_ENOUGH_SPACE));
        assertNothingStaged(folder);
    }

    @Test
    void aRefusedUploadLeavesNothingInTheScratchFolder() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        BackupService tight = service(folder, new FlakyDisk(what -> false, 0));
        try (java.io.InputStream upload = Files.newInputStream(file)) {
            assertThatThrownBy(() -> tight.stage(upload)).isInstanceOfSatisfying(BackupException.class,
                    e -> assertThat(e.reason()).isEqualTo(Reason.NOT_ENOUGH_SPACE));
        }
        assertNothingStaged(folder);
    }

    @Test
    void aFileThatHoldsMoreThanItsManifestStatesIsRefusedAndNothingStaysStaged() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));
        long bytes = databaseBytesOf(file);
        Path understated = rewriteManifest(file, "understated.zip", text -> text.replaceAll("databaseBytes=\\d+", "databaseBytes=" + (bytes / 2)));
        assertRefused(folder, understated, Reason.DAMAGED);
    }

    // ----- the gate

    @Test
    void aRestoreWaitsForOpenConnectionsAndIsRefusedWhenTheyStayOpen() throws Exception {
        Path folder = folder("data");
        BackupFixtures.open(folder).fill();
        Path file = backup(folder, temp.resolve("backup.zip"));

        DatabaseGate gate = new DatabaseGate();
        GatedDataSource gated = new GatedDataSource(BackupFixtures.open(folder).dataSource, gate);
        BackupService service = new BackupService(folder, gate, "1.2.3", BackupFixtures.CLOCK, Duration.ofMillis(300));
        String before = content(folder);

        Connection open = gated.getConnection();
        RestorePlan plan = service.stage(file);
        assertThatThrownBy(() -> service.restore(plan.token(), "RESTORE")).isInstanceOfSatisfying(BackupException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.BUSY));
        assertThat(content(folder)).isEqualTo(before);

        // A statement run through the gated connection still works, and once it is closed the restore goes through.
        assertThat(open.createStatement().executeQuery("select count(*) from account").getInt(1)).isEqualTo(4);
        open.close();
        open.close(); // closing twice gives the permit back once
        service.restore(plan.token(), "RESTORE");
        try (Connection again = gated.getConnection()) {
            assertThat(again.createStatement().executeQuery("select count(*) from account").getInt(1)).isEqualTo(4);
        }
    }

    // ----- the stored fixture

    /**
     * A backup of format version 1, made by this version and stored in the repository. Every later
     * version of the application must still restore it (AGENTS.md, hard rule 4): never regenerate
     * this file, add a new one next to it when the format changes.
     */
    @Test
    void theStoredFormat1BackupStillRestores() throws Exception {
        Path folder = folder("data");
        Path file = temp.resolve("format-1.zip");
        Files.copy(Path.of("src/test/fixtures/backup/format-1.zip"), file);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().formatVersion()).isEqualTo(1);
        assertThat(plan.backup()).isEqualTo(new Summary(4, 5, 5));
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.count("account")).isEqualTo(4);
        assertThat(restored.accounts.list(false)).extracting(a -> a.account().name())
                .containsExactlyInAnyOrder("Everyday", "Rainy day", "Example Client BV account", "Example Loan");
        assertThat(restored.transactions.all(0).items()).hasSize(5)
                .anySatisfy(t -> assertThat(t.note()).isEqualTo(BackupFixtures.NOTE))
                .anySatisfy(t -> assertThat(t.counterpartyName()).isEqualTo("Example Energy"));
        assertThat(restored.accounts.history(1)).extracting(b -> b.amount().cents()).containsExactly(100000L, 123456L);
        assertThat(restored.count("reservation")).as("an old backup holds no reservations").isZero();
        assertThat(restored.count("transaction_split")).as("an old backup holds no splits").isZero();
        assertThat(restored.count("transaction_split_part")).isZero();
    }

    /**
     * A backup made by the version before the private-expenses source (database version 18, issue #117) still restores, is migrated to the
     * newest version and keeps every row; the new source is then accepted by the database.
     */
    @Test
    void aBackupAtDatabaseVersion18RestoresEndsAtTheNewVersionAndKeepsItsRows() throws Exception {
        Path folder = folder("data");
        org.sqlite.SQLiteConfig config = new org.sqlite.SQLiteConfig();
        config.enforceForeignKeys(true);
        org.sqlite.SQLiteDataSource dataSource = new org.sqlite.SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        org.flywaydb.core.Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("18").load().migrate();
        org.springframework.jdbc.core.simple.JdbcClient old = org.springframework.jdbc.core.simple.JdbcClient.create(dataSource);
        old.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', 'bank', "
                + "'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        old.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, reference, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -1234, 'Corner Grocery', 'groceries', 'booked', 'bank', "
                + "'ref-7', 'f7', 'raw', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        old.sql("insert into transaction_note (transaction_id, note, updated_at) values (7, 'a note', '2026-06-17T10:00:00Z')").update();
        Path file = backup(folder, temp.resolve("v18.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("18");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(restored.transactions.all(0).items()).singleElement().satisfies(t -> {
            assertThat(t.note()).isEqualTo("a note");
            assertThat(t.amount().cents()).isEqualTo(-1234);
        });
        assertThat(restored.accounts.ensureBookkeepingAccount().source()).isEqualTo(finances.accounts.Source.BOOKKEEPING);
        assertThat(restored.jdbc.sql("pragma integrity_check").query(String.class).list()).containsExactly("ok");
    }

    /**
     * A backup made by the version before budgets (database version 21, issue #119) still restores, is migrated to the newest version, keeps
     * its categories and gets an empty budget table; a budget set afterwards is accepted.
     */
    @Test
    void aBackupAtDatabaseVersion21RestoresAndGetsAnEmptyBudgetTable() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "21");
        old.fill();
        Path file = backup(folder, temp.resolve("v21.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("21");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("budget")).as("an old backup holds no budgets").isZero();
        assertThat(restored.count("category")).isGreaterThan(10);
        assertThat(restored.count("transaction_split_part")).isEqualTo(2);
        restored.jdbc.sql("insert into budget (category_id, from_month, limit_cents, set_at) values ((select id from category where name = 'Groceries'), "
                + "'2026-06', 40000, '2026-06-15T10:00:00Z')").update();
        assertThat(restored.count("budget")).isEqualTo(1);
    }

    /**
     * A backup made before hand pairing (database version 22, issue #148) still restores, is migrated to the newest version, keeps its
     * transfer choices and gets an empty rejection table; a rejection set afterwards is accepted.
     */
    @Test
    void aBackupAtDatabaseVersion22RestoresAndGetsAnEmptyRejectionTable() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "22");
        old.fill();
        Path file = backup(folder, temp.resolve("v22.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("22");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("transfer_rejection")).as("an old backup holds no rejections").isZero();
        assertThat(restored.count("transfer_choice")).isEqualTo(3);
        restored.jdbc.sql("insert into transfer_rejection (out_transaction_id, in_transaction_id, set_at) select a.id, b.id, '2026-06-15T10:00:00Z' "
                + "from transactions a join transactions b on b.description = 'Invoice 1' where a.description = 'Groceries'").update();
        assertThat(restored.count("transfer_rejection")).isEqualTo(1);
    }

    /**
     * A backup made before the amount put in (database version 26, issue #124) still restores, is migrated to the newest version, keeps
     * its rows and gets an empty {@code investment_flow} table; a flow entered afterwards is accepted.
     */
    @Test
    void aBackupAtDatabaseVersion26RestoresAndGetsAnEmptyInvestmentFlowTable() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "26");
        old.fill();
        Path file = backup(folder, temp.resolve("v26.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("26");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("investment_flow")).as("an old backup holds no deposits or withdrawals").isZero();
        assertThat(restored.count("account")).isEqualTo(4);
        restored.jdbc.sql("insert into investment_flow (account_id, flow_date, amount_cents, entered_at) values (1, '2026-06-01', 10000, '2026-06-01T10:00:00Z')")
                .update();
        assertThat(restored.count("investment_flow")).isEqualTo(1);
    }

    @Test
    void depositsAndWithdrawalsSurviveABackupAndRestoreOfTheSameData() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        original.jdbc.sql("insert into investment_flow (account_id, flow_date, amount_cents, entered_at) values (1, '2026-05-01', 100000, '2026-05-02T10:00:00Z')")
                .update();
        original.jdbc.sql("insert into investment_flow (account_id, flow_date, amount_cents, entered_at) values (1, '2026-06-01', -20000, '2026-06-02T10:00:00Z')")
                .update();
        Path file = backup(folder, temp.resolve("flows.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select flow_date || ':' || amount_cents from investment_flow order by id").query(String.class).list())
                .containsExactly("2026-05-01:100000", "2026-06-01:-20000");
    }

    /**
     * A backup made before savings goals (database version 27, issue #126) still restores, is migrated to the newest version, keeps its
     * rows and gets an empty {@code savings_goal} table; a goal entered afterwards is accepted.
     */
    @Test
    void aBackupAtDatabaseVersion27RestoresAndGetsEmptySavingsGoalAndDebtTables() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "27");
        old.fill();
        Path file = backup(folder, temp.resolve("v27.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("27");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("savings_goal")).as("an old backup holds no goals").isZero();
        assertThat(restored.count("debt")).as("an old backup holds no debt kinds").isZero();
        assertThat(restored.count("debt_terms")).as("an old backup holds no debt terms").isZero();
        assertThat(restored.count("account")).isEqualTo(4);
        restored.jdbc.sql("insert into savings_goal (account_id, name, target_cents, created_at) values (2, 'New bike', 100000, '2026-06-01T10:00:00Z')").update();
        assertThat(restored.count("savings_goal")).isEqualTo(1);
    }

    @Test
    void savingsGoalsSurviveABackupAndRestoreOfTheSameData() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        original.jdbc.sql("insert into savings_goal (account_id, name, target_cents, target_date, share_cents, status, created_at, changed_at) values "
                + "(2, 'New bike', 100000, '2027-06-30', 50000, 'active', '2026-06-01T10:00:00Z', null)").update();
        original.jdbc.sql("insert into savings_goal (account_id, name, target_cents, target_date, share_cents, status, created_at, changed_at) values "
                + "(2, 'Holiday', 120000, null, null, 'reached', '2026-06-02T10:00:00Z', '2026-06-03T10:00:00Z')").update();
        Path file = backup(folder, temp.resolve("goals.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select account_id || ':' || name || ':' || target_cents || ':' || ifnull(target_date, '-') || ':' || ifnull(share_cents, '-') || ':' "
                + "|| status || ':' || created_at || ':' || ifnull(changed_at, '-') from savings_goal order by id").query(String.class).list())
                .containsExactly("2:New bike:100000:2027-06-30:50000:active:2026-06-01T10:00:00Z:-",
                        "2:Holiday:120000:-:-:reached:2026-06-02T10:00:00Z:2026-06-03T10:00:00Z");
    }

    /**
     * A backup made before the debt terms (database version 28, issue #125) still restores, is migrated to the newest version, keeps its
     * rows and gets empty {@code debt} and {@code debt_terms} tables; terms entered afterwards are accepted.
     */
    @Test
    void aBackupAtDatabaseVersion28RestoresAndGetsEmptyDebtTables() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "28");
        old.fill();
        Path file = backup(folder, temp.resolve("v28.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("28");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.count("debt")).as("an old backup holds no debt kinds").isZero();
        assertThat(restored.count("debt_terms")).as("an old backup holds no debt terms").isZero();
        assertThat(restored.count("account")).isEqualTo(4);
        restored.jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (4, 'general', '2026-06-01T10:00:00Z')").update();
        restored.jdbc.sql("insert into debt_terms (account_id, applies_from, rate_thousandths, monthly_amount_cents, entered_at) "
                + "values (4, '2026-06-01', 6000, 20000, '2026-06-01T10:00:00Z')").update();
        assertThat(restored.count("debt_terms")).isEqualTo(1);
    }

    /**
     * A backup made before the built-in income source (database version 29, issue #296) still restores and is migrated to the newest
     * version; the source is added only when the backup holds private expenses.
     */
    @Test
    void aBackupAtDatabaseVersion29RestoresAndGetsTheBuiltInIncomeSourceOnlyWithExpenses() throws Exception {
        Path folder = folder("data");
        BackupFixtures old = BackupFixtures.openOlder(folder, "29");
        old.fill();
        old.jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Private expenses (bookkeeping)', 'private', 'current', "
                + "'bookkeeping', '2026-06-01T10:00:00Z')").update();
        old.jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, status, source, reference, fingerprint, occurrence, raw, "
                + "first_seen_at, last_seen_at) values ((select id from account where source = 'bookkeeping'), '2026-06-02', -1234, 'booked', "
                + "'bookkeeping', 'exp-1', 'f-exp-1', 1, 'raw', '2026-06-02T10:00:00Z', '2026-06-02T10:00:00Z')").update();
        Path file = backup(folder, temp.resolve("v29.zip"));
        BackupFixtures.wipe(folder);

        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("29");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select max(cast(version as integer)) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version());
        assertThat(restored.jdbc.sql("select name from income_source where builtin = 'business_paid'").query(String.class).list())
                .containsExactly("Paid by the business");
        assertThat(restored.count("account")).isEqualTo(5);
    }

    @Test
    void debtKindsAndTermsSurviveABackupAndRestoreOfTheSameData() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        original.jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (4, 'student', '2026-06-02T10:00:00Z')").update();
        original.jdbc.sql("insert into debt_terms (account_id, applies_from, rate_thousandths, monthly_amount_cents, entered_at) "
                + "values (4, '2026-01-01', 2565, 10000, '2026-06-02T10:00:00Z')").update();
        original.jdbc.sql("insert into debt_terms (account_id, applies_from, rate_thousandths, monthly_amount_cents, entered_at) "
                + "values (4, '2026-04-01', 2565, 0, '2026-06-02T10:00:00Z')").update();
        Path file = backup(folder, temp.resolve("debt.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.jdbc.sql("select debt_kind from debt").query(String.class).list()).containsExactly("student");
        assertThat(restored.jdbc.sql("select applies_from || ':' || rate_thousandths || ':' || monthly_amount_cents from debt_terms order by id")
                .query(String.class).list()).containsExactly("2026-01-01:2565:10000", "2026-04-01:2565:0");
    }

    @Test
    void budgetsSurviveABackupAndRestoreOfTheSameData() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        original.jdbc.sql("insert into budget (category_id, from_month, limit_cents, set_at) values ((select id from category where name = 'Groceries'), "
                + "'2026-05', 40000, '2026-05-02T10:00:00Z')").update();
        original.jdbc.sql("insert into budget (category_id, from_month, limit_cents, set_at) values ((select id from category where name = 'Groceries'), "
                + "'2026-06', null, '2026-06-02T10:00:00Z')").update();
        original.jdbc.sql("insert into budget (category_id, from_month, limit_cents, set_at) values ((select id from category where name = 'Eating out'), "
                + "'2026-06', 15000, '2026-06-02T10:00:00Z')").update();
        String before = original.budgetRows();
        assertThat(before).contains("40000").contains("15000");
        Path file = backup(folder, temp.resolve("budgets.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        assertThat(BackupFixtures.open(folder).budgetRows()).isEqualTo(before);
    }

    @Test
    void aBackupWipeRestoreBringsBackOpenAndClosedReservationsWithTheirLinks() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        var yearly = original.reservations.create("Example Insurance premium", finances.accounts.Scope.PRIVATE,
                finances.money.Money.parse("1234.56"), java.time.LocalDate.of(2026, 12, 31), true, null);
        original.reservations.close(yearly.id()); // closed, and its next round is open and linked
        original.reservations.create("Example Telecom bundle", finances.accounts.Scope.BUSINESS, finances.money.Money.parse("100.00"),
                java.time.LocalDate.of(2026, 9, 1), false, finances.money.Money.parse("40.00"));
        String before = original.reservationRows();
        assertThat(before).contains("Example Insurance premium").contains("Example Telecom bundle");
        Path file = backup(folder, temp.resolve("reservations.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.reservationRows()).isEqualTo(before);
        assertThat(restored.reservations.closed(finances.accounts.Scope.PRIVATE)).hasSize(1);
        assertThat(restored.reservations.open(finances.accounts.Scope.PRIVATE)).singleElement()
                .satisfies(next -> assertThat(next.followsId()).isEqualTo(yearly.id()));
        assertThat(restored.reservations.open(finances.accounts.Scope.BUSINESS)).hasSize(1);
    }

    @Test
    void aBackupWipeRestoreBringsBackFixedCostsAndTheirTicks() throws Exception {
        Path folder = folder("data");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        long account = original.accounts.list(false).stream().filter(a -> a.account().name().equals("Everyday")).findFirst().orElseThrow()
                .account().id();
        var rent = original.fixedCosts.create("Example Landlord rent", finances.accounts.Scope.PRIVATE, finances.money.Money.parse("1234.56"),
                finances.money.Rhythm.MONTHLY, java.time.LocalDate.of(2026, 1, 31), "Example Landlord", "NL10SHOP0000000101", account);
        original.fixedCosts.create("Example Insurance", finances.accounts.Scope.BUSINESS, finances.money.Money.parse("100.00"),
                finances.money.Rhythm.QUARTERLY, java.time.LocalDate.of(2026, 3, 15), null, null, null);
        original.fixedCosts.tick(rent.id()); // the backup clock is in June 2026: a monthly charge falls in it
        String before = original.fixedCostRows();
        assertThat(before).contains("Example Landlord rent").contains("2026-06");
        Path file = backup(folder, temp.resolve("fixed-costs.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.fixedCostRows()).isEqualTo(before);
    }

    @Test
    void aVersionNineBackupRestoresAndMigratesWithNoFixedCosts() throws Exception {
        Path old = folder("v9");
        BackupFixtures older = BackupFixtures.openOlder(old, "9");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("v9.zip"));

        Path fresh = folder("fresh9");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("9");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(restored.count("fixed_cost")).isZero();
        assertThat(restored.count("fixed_cost_paid")).isZero();
    }

    @Test
    void aVersionEighteenBackupRestoresAndMigratesWithNoIncomeSources() throws Exception {
        Path old = folder("v18");
        BackupFixtures older = BackupFixtures.openOlder(old, "18");
        older.accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        Path file = backup(old, temp.resolve("v18.zip"));

        Path fresh = folder("fresh18");
        BackupService service = service(fresh);
        RestorePlan plan = service.stage(file);
        assertThat(plan.manifest().schemaVersion()).isEqualTo("18");
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(fresh);
        assertThat(restored.count("account")).isEqualTo(1);
        assertThat(restored.count("income_source")).isZero();
        assertThat(restored.count("income_expected")).isZero();
        assertThat(restored.count("income_choice")).isZero();
    }

    @Test
    void incomeSourcesExpectedAmountsAndChoicesAreInTheBackupAndComeBack() throws Exception {
        Path folder = folder("income");
        BackupFixtures original = BackupFixtures.open(folder).fill();
        original.jdbc.sql("insert into income_source (id, name, kind, created_at) values (1, 'Pay from Example Client BV', 'irregular', "
                + "'2026-06-01T10:00:00Z')").update();
        original.jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) values (1, '2026-06', 123456, "
                + "'2026-06-01T10:00:00Z')").update();
        original.jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) select id, 1, '2026-06', "
                + "'2026-06-07T10:00:00Z' from transactions where description = 'Invoice 1'").update();
        Path file = backup(folder, temp.resolve("income.zip"));

        BackupFixtures.wipe(folder);
        BackupService service = service(folder);
        RestorePlan plan = service.stage(file);
        service.restore(plan.token(), "RESTORE");

        BackupFixtures restored = BackupFixtures.open(folder);
        assertThat(restored.count("income_source")).isEqualTo(1);
        assertThat(restored.count("income_expected")).isEqualTo(1);
        assertThat(restored.count("income_choice")).isEqualTo(1);
    }

    /** Run once to (re)create the stored fixture: {@code ./mvnw test -Dtest=BackupServiceTest -Dfinances.writeBackupFixture=src/test/fixtures/backup/format-N.zip}. */
    @Test
    @EnabledIfSystemProperty(named = "finances.writeBackupFixture", matches = ".+")
    void writeTheFixture() throws Exception {
        Path folder = folder("fixture");
        BackupFixtures.open(folder).fill();
        Path made = backup(folder, temp.resolve("fixture.zip"));
        Files.copy(made, Path.of(System.getProperty("finances.writeBackupFixture")), StandardCopyOption.REPLACE_EXISTING);
    }

    // ----- helpers

    private record Entry(String name, byte[] bytes) {
    }

    private static Entry entry(String name, byte[] bytes) {
        return new Entry(name, bytes);
    }

    private Path zip(String name, Entry... entries) throws IOException {
        Path file = temp.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Entry entry : entries) {
                out.putNextEntry(new ZipEntry(entry.name()));
                out.write(entry.bytes());
                out.closeEntry();
            }
        }
        return file;
    }

    private Path rewriteManifest(Path source, String name, java.util.function.UnaryOperator<String> change) throws IOException {
        try (ZipFile zip = new ZipFile(source.toFile())) {
            String manifest = new String(zip.getInputStream(zip.getEntry("manifest.properties")).readAllBytes(), StandardCharsets.UTF_8);
            byte[] database = zip.getInputStream(zip.getEntry("finances.db")).readAllBytes();
            return zip(name, entry("manifest.properties", change.apply(manifest).getBytes(StandardCharsets.UTF_8)), entry("finances.db", database));
        }
    }

    @SuppressWarnings("unused")
    private static byte[] bytes(ByteArrayOutputStream stream) {
        return stream.toByteArray();
    }
}
