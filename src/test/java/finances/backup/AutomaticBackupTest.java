package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.backup.AutomaticBackup.Copy;
import finances.backup.AutomaticBackup.Reason;
import finances.settings.AutomationSettings;
import finances.settings.AutomationSettings.BackupEvery;
import finances.settings.AutomationSettings.BackupPlan;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Backups the app makes by itself, on real files (docs/decisions/automatic-backups.md). Fictional data only. */
class AutomaticBackupTest {

    /** Moved by a test; its zone is ahead of UTC, so a day is the owner's day. */
    private static final class Moved extends Clock {

        private Instant now = Instant.parse("2026-11-15T23:30:00Z"); // 00:30 on the 16th for the owner

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Europe/Amsterdam");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TempDir
    Path temp;

    private final Moved clock = new Moved();
    private final List<Instant> told = new ArrayList<>();
    private Path data;
    private Path disk;
    private BackupFixtures live;
    private AutomationSettings settings;
    private AutomaticBackup automatic;

    @BeforeEach
    void open() throws IOException {
        data = Files.createDirectories(temp.resolve("data"));
        disk = Files.createDirectories(temp.resolve("disk"));
        live = BackupFixtures.open(data).fill();
        live.jdbc.sql("update automatic_backup_state set since = ?").param(clock.now.toString()).update();
        settings = new AutomationSettings(live.jdbc, clock);
        automatic = new AutomaticBackup(new BackupService(data, new DatabaseGate(), "1.2.3", clock), settings, told::add, data, live.jdbc, clock);
    }

    private void days(long days) {
        clock.now = clock.now.plus(Duration.ofDays(days));
    }

    private boolean plan(BackupEvery every, int keep, Path folder) {
        BackupPlan before = settings.backup();
        settings.setBackup(new BackupPlan(every, keep, folder == null ? null : folder.toString()));
        return automatic.planChanged(before);
    }

    private static List<String> files(Path folder) throws IOException {
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void withoutAnyChoiceOneIsMadeEveryWeekInTheDataFolderOnlyForTheOwnerAndItRestores() throws IOException {
        assertThat(settings.backup()).isEqualTo(new BackupPlan(BackupEvery.WEEK, 4, null));
        automatic.afterDailyRun();
        assertThat(automatic.copies()).singleElement().satisfies(copy -> {
            assertThat(copy.name()).isEqualTo("finances-automatic-backup-20261115-233000.zip");
            assertThat(copy.madeAt()).isEqualTo(clock.now);
        });
        assertThat(Files.getPosixFilePermissions(data.resolve("backups"))).hasSize(3);
        assertThat(Files.getPosixFilePermissions(data.resolve("backups").resolve(automatic.copies().getFirst().name()))).hasSize(2);
        assertThat(automatic.state().lastOkAt()).isEqualTo(clock.now);

        days(6);
        automatic.afterDailyRun();
        assertThat(automatic.copies()).as("not yet a week").hasSize(1);
        days(1);
        automatic.afterDailyRun();
        assertThat(automatic.copies()).hasSize(2);

        RestorePlan plan = automatic.stage(automatic.copies().getLast().name());
        assertThat(plan.backup()).as("the content of the fixture").isEqualTo(new Summary(4, 5, 5));
        assertThat(told).isEmpty();
    }

    @Test
    void aDayIsADayOfTheOwnerAlsoWhenTheRunStartsALittleEarlier() {
        plan(BackupEvery.DAY, 4, null);
        automatic.afterDailyRun();
        assertThat(automatic.due()).isFalse();
        clock.now = clock.now.plus(Duration.ofHours(23)).plus(Duration.ofMinutes(50));
        assertThat(automatic.due()).as("00:20 the next day").isTrue();
    }

    @Test
    void theNewestStayAndOnlyWhatItMadeItselfIsDeleted() throws IOException {
        for (String other : List.of("finances-backup-20200101-000000.zip", "holiday.zip", "finances-automatic-backup-old.zip", "finances-automatic-backup-20200101-000000.zip.txt")) {
            Files.writeString(disk.resolve(other), "mine");
        }
        Files.writeString(disk.resolve("finances-automatic-backup-20200101-000000.zip.part"), "cut off");
        plan(BackupEvery.DAY, 2, disk);
        for (int day = 0; day < 4; day++) {
            automatic.afterDailyRun();
            days(1);
        }
        assertThat(automatic.copies()).extracting(Copy::name).containsExactly("finances-automatic-backup-20261118-233000.zip", "finances-automatic-backup-20261117-233000.zip");
        assertThat(files(disk)).hasSize(6).contains("finances-backup-20200101-000000.zip", "holiday.zip", "finances-automatic-backup-old.zip",
                "finances-automatic-backup-20200101-000000.zip.txt").noneMatch(name -> name.endsWith(".part"));
        assertThat(files(data)).as("the folder of the app is not used").doesNotContain("backups");
    }

    @Test
    void aFolderThatIsGoneIsNotMadeAgainTheOwnerIsToldOnceAndNothingOldIsLost() throws IOException {
        plan(BackupEvery.DAY, 4, disk);
        automatic.afterDailyRun();
        Path away = temp.resolve("unplugged");
        Files.move(disk, away);
        days(1);
        Instant first = clock.now;
        automatic.afterDailyRun();
        assertThat(disk).as("not on the wrong disk").doesNotExist();
        assertThat(automatic.state().reason()).isEqualTo(Reason.FOLDER_MISSING);
        assertThat(automatic.needsAttention()).isTrue();
        assertThat(automatic.copies()).isEmpty();
        days(1);
        automatic.afterDailyRun();
        assertThat(told).as("the same moment both times, and an event is sent once").containsExactly(first, first);
        assertThat(automatic.state().lastOkAt()).as("the last good one is still known").isEqualTo(first.minus(Duration.ofDays(1)));

        Files.move(away, disk);
        automatic.afterDailyRun();
        assertThat(automatic.state().failing()).isFalse();
        assertThat(automatic.needsAttention()).isFalse();
        assertThat(automatic.copies()).hasSize(2);
    }

    @Test
    void aDiskThatIsFullOrGivesBackSomethingElseLeavesNoFileAndDeletesNothing() throws IOException {
        plan(BackupEvery.DAY, 1, disk);
        automatic.afterDailyRun();
        String good = "finances-automatic-backup-20261115-233000.zip";
        days(1);

        boolean[] full = {true};
        AutomaticBackup broken = new AutomaticBackup(new BackupService(data, new DatabaseGate(), "1.2.3", clock), settings, told::add, data, live.jdbc, clock) {
            @Override
            long free(Path folder) {
                return full[0] ? 1 : Long.MAX_VALUE;
            }

            @Override
            void readBack(Path file) {
                assertThat(file).as("it was written").isRegularFile();
                throw new BackupException(BackupException.Reason.DAMAGED, "damaged");
            }
        };
        broken.afterDailyRun();
        assertThat(broken.state().reason()).isEqualTo(Reason.NO_ROOM);
        assertThat(files(disk)).containsExactly(good);
        full[0] = false;
        broken.afterDailyRun();
        assertThat(broken.state().reason()).isEqualTo(Reason.FAILED);
        assertThat(files(disk)).as("the damaged copy is gone, the good one is not").containsExactly(good);
        assertThat(told).hasSize(2);

        Path inTheWay = Files.createDirectories(disk.resolve("finances-automatic-backup-20261116-233000.zip.part").resolve("x")).getParent();
        assertThat(automatic.make()).as("the disk refuses the file").contains(Reason.FAILED);
        assertThat(files(disk)).containsExactly(good, inTheWay.getFileName().toString());
    }

    @Test
    void aClockThatWasWrongOnceNeitherDeletesTheNewCopyNorStopsTheNextOnes() throws IOException {
        plan(BackupEvery.WEEK, 2, disk);
        for (String future : List.of("20300101-000000", "20300102-000000", "20300103-000000")) {
            Files.writeString(disk.resolve("finances-automatic-backup-" + future + ".zip"), "x");
        }
        assertThat(automatic.lastGood()).isEmpty();
        assertThat(automatic.due()).isTrue();
        automatic.afterDailyRun();
        assertThat(files(disk)).containsExactly("finances-automatic-backup-20261115-233000.zip", "finances-automatic-backup-20300103-000000.zip");
        assertThat(automatic.lastGood()).contains(clock.now);
    }

    @Test
    void anotherFolderStartsAgainAndAnotherNumberLeavesAFailureAsItIs() throws IOException {
        assertThat(plan(BackupEvery.WEEK, 4, disk)).as("a copy is made at once").isTrue();
        automatic.make();
        assertThat(automatic.due()).isFalse();
        Path second = Files.createDirectories(temp.resolve("second"));
        assertThat(plan(BackupEvery.WEEK, 4, second)).isTrue();
        assertThat(automatic.lastGood()).as("nothing in this folder yet").isEmpty();
        assertThat(automatic.due()).isTrue();

        Files.delete(second);
        automatic.make();
        assertThat(plan(BackupEvery.DAY, 9, second)).isFalse();
        assertThat(automatic.state().failing()).isTrue();
        assertThat(plan(BackupEvery.OFF, 9, second)).isFalse();
        assertThat(plan(BackupEvery.DAY, 9, second)).as("switched on again").isTrue();
        assertThat(automatic.state().failing()).isFalse();
    }

    @Test
    void aRestoreOfAnotherDayDeletesNoCopiesAndIsNotLate() throws IOException {
        plan(BackupEvery.DAY, 30, disk);
        automatic.make();
        settings.setBackup(new BackupPlan(BackupEvery.DAY, 4, disk.toString())); // what the older backup holds
        live.jdbc.sql("update automatic_backup_state set since = '2026-01-01T00:00:00Z', last_ok_at = '2026-01-01T00:00:00Z'").update();
        assertThat(automatic.needsAttention()).isTrue();
        BackupService service = new BackupService(data, new DatabaseGate(), "1.2.3", clock);
        Path older = service.backupTo(temp.resolve("older.zip"));
        plan(BackupEvery.DAY, 30, disk);
        automatic.make();

        service.restore(service.stage(older).token(), BackupService.RESTORE_WORD);
        assertThat(settings.backup()).isEqualTo(new BackupPlan(BackupEvery.DAY, 30, disk.toString()));
        assertThat(automatic.needsAttention()).isFalse();
        assertThat(automatic.state().lastOkAt()).as("the copy that is there").isEqualTo(clock.now);
    }

    @Test
    void aFolderThatTheMachineEmptiesIsRefused() throws IOException {
        Path emptied = Files.createDirectories(temp.resolve("emptied"));
        AutomaticBackup installed = new AutomaticBackup(new BackupService(data, new DatabaseGate(), "1.2.3", clock), settings, told::add, data, live.jdbc, clock) {
            @Override
            List<Path> emptied() {
                return List.of(emptied);
            }
        };
        assertThat(installed.check(emptied.toString())).contains(Reason.FOLDER_TEMPORARY);
        assertThat(installed.check(Files.createDirectory(emptied.resolve("in")).toString())).contains(Reason.FOLDER_TEMPORARY);
        assertThat(installed.check(Files.createSymbolicLink(temp.resolve("link"), emptied).toString())).as("through a link").contains(Reason.FOLDER_TEMPORARY);
        assertThat(installed.check(disk.toString())).isEmpty();
        assertThat(automatic.emptied()).containsExactly(Path.of("/tmp"), Path.of("/var/tmp"));
    }

    @Test
    void offMakesNothingAndAsksForNothing() {
        plan(BackupEvery.OFF, 4, null);
        days(100);
        automatic.afterDailyRun();
        assertThat(automatic.copies()).isEmpty();
        assertThat(automatic.needsAttention()).isFalse();
    }

    @Test
    void whenNoRunCameForLongTheOwnerIsAskedToLook() {
        plan(BackupEvery.WEEK, 4, null);
        assertThat(automatic.needsAttention()).as("just switched on").isFalse();
        days(20);
        assertThat(automatic.needsAttention()).isFalse();
        days(1);
        assertThat(automatic.needsAttention()).isTrue();
        automatic.make();
        assertThat(automatic.needsAttention()).isFalse();
    }

    @Test
    void aFolderOfTheAppOrNoFolderIsRefused() throws IOException {
        Files.createDirectories(data.resolve("secrets"));
        Files.createDirectories(data.resolve("backups"));
        assertThat(automatic.check(disk.toString())).isEmpty();
        assertThat(automatic.check(data.resolve("backups").toString())).isEmpty();
        assertThat(automatic.check(data.resolve("secrets").toString())).contains(Reason.FOLDER_REFUSED);
        assertThat(automatic.check(data.toString())).contains(Reason.FOLDER_REFUSED);
        assertThat(automatic.check(temp.resolve("nowhere").toString())).contains(Reason.FOLDER_MISSING);
        assertThat(automatic.check("backups")).as("not from the root").contains(Reason.NO_PATH);
        assertThat(automatic.check("a\0b")).contains(Reason.NO_PATH);
        assertThat(automatic.check(Files.writeString(temp.resolve("file"), "x").toString())).contains(Reason.FOLDER_MISSING);
    }

    @Test
    void onlyACopyOfItsOwnCanBeRestored() throws IOException {
        automatic.make();
        Files.writeString(temp.resolve("other.zip"), "x");
        for (String name : List.of("../../other.zip", "finances-automatic-backup-20200101-000000.zip", "")) {
            assertThatThrownBy(() -> automatic.stage(name)).as(name).isInstanceOf(BackupException.class);
        }
    }

    @Test
    void twoInOneSecondAreTwoFilesAndADamagedOneIsNoticed() throws IOException {
        assertThat(automatic.make()).isEmpty();
        assertThat(automatic.make()).isEmpty();
        assertThat(automatic.copies()).hasSize(2);

        Path file = data.resolve("backups").resolve(automatic.copies().getFirst().name());
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length / 2));
        assertThatThrownBy(() -> new BackupService(data, new DatabaseGate(), "1.2.3", clock).requireWhole(file)).isInstanceOf(BackupException.class);
    }
}
