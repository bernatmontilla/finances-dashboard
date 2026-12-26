package finances.backup;

import finances.data.DataFolder;
import finances.settings.AutomationSettings.BackupPlan;
import finances.settings.AutomationSettings;
import finances.sync.AfterDailyRun;
import finances.sync.NotificationKind;
import finances.sync.NotificationMessages;
import finances.sync.NotificationService;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Makes a backup by itself every day or week, at the end of the daily run, and keeps the newest few (docs/decisions/automatic-backups.md). The file is the
 * one of {@link BackupService}, so it is restored like any other. It only ever deletes files it made itself, known by their name, and only after a new one
 * was written and read back. A folder the owner named is never created: when its disk is not there the copy must fail and say so, not land on the
 * wrong disk. Nothing is logged: the outcome is stored, and shown in Settings.
 */
@Service
public class AutomaticBackup implements AfterDailyRun {

    private static final List<Path> TEMPORARY = List.of(Path.of("/tmp"), Path.of("/var/tmp"));

    /** The folder in the data folder that is used while the owner named none. */
    static final String DEFAULT_FOLDER = "backups";

    /** Another name than a backup made by hand, so that one is never taken for ours and deleted. */
    private static final String PREFIX = "finances-automatic-backup-";
    private static final Pattern OURS = Pattern.compile("finances-automatic-backup-\\d{8}-\\d{6}\\.zip");

    private static final Pattern HALF = Pattern.compile(OURS.pattern() + "\\.part");

    /** Why no copy could be made. */
    public enum Reason {
        NO_PATH, FOLDER_MISSING, FOLDER_REFUSED, FOLDER_TEMPORARY, NO_ROOM, FAILED;

        public String messageKey() {
            return "autobackup.reason." + name().toLowerCase(java.util.Locale.ROOT);
        }

        static Reason of(String stored) {
            for (Reason reason : values()) {
                if (reason.name().equals(stored)) {
                    return reason;
                }
            }
            return FAILED;
        }
    }

    /** How it stands: the last copy that was made, and the failure since then, if any. */
    public record State(Instant since, Instant lastOkAt, Instant failingSince, Instant failedAt, Reason reason) {

        public boolean failing() {
            return failedAt != null;
        }
    }

    /** A copy the app made that is still in the folder. */
    public record Copy(String name, Instant madeAt, long bytes) {
    }

    private final BackupService backups;
    private final AutomationSettings settings;
    private final Consumer<Instant> tell;
    private final Path dataFolder;
    private final JdbcClient jdbc;
    private final Clock clock;

    @Autowired
    AutomaticBackup(BackupService backups, AutomationSettings settings, NotificationService notifications, DataFolder dataFolder, JdbcClient jdbc, Clock clock) {
        this(backups, settings, since -> notifications.send(NotificationKind.BACKUP_FAILED, "backup:" + since, NotificationMessages.backupFailed()), dataFolder.path(),
                jdbc, clock);
    }

    /** @param tell called after a run that failed, with the moment it began to fail: the owner is told once per such moment */
    AutomaticBackup(BackupService backups, AutomationSettings settings, Consumer<Instant> tell, Path dataFolder, JdbcClient jdbc, Clock clock) {
        this.backups = backups;
        this.settings = settings;
        this.tell = tell;
        this.dataFolder = dataFolder;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public State state() {
        return jdbc.sql("select since, last_ok_at, failing_since, failed_at, failed_reason from automatic_backup_state where id = 1")
                .query((rs, row) -> new State(Instant.parse(rs.getString("since")), instant(rs.getString("last_ok_at")), instant(rs.getString("failing_since")),
                        instant(rs.getString("failed_at")), rs.getString("failed_reason") == null ? null : Reason.of(rs.getString("failed_reason"))))
                .single();
    }

    private static Instant instant(String value) {
        return value == null ? null : Instant.parse(value);
    }

    /**
     * Whether the owner must look: the last try failed, or nothing was made for three times as long as it should take, which is what a machine that is off at
     * the hour of the daily run looks like. Never while it is switched off.
     */
    public boolean needsAttention() {
        BackupPlan plan = settings.backup();
        return plan.on() && (state().failing() || late(plan, state()));
    }

    private boolean late(BackupPlan plan, State state) {
        Instant from = state.lastOkAt() == null || state.lastOkAt().isBefore(state.since()) ? state.since() : state.lastOkAt();
        return Duration.between(from, clock.instant()).toDays() >= 3L * plan.days();
    }

    /**
     * When the newest copy was made that the owner can go back to: the newest in the folder, or the last one that is known when the folder cannot be read. A copy
     * from the future (the clock was wrong once) does not count.
     */
    public Optional<Instant> lastGood() {
        if (settings.backup().folder() != null && check(folderText()).isPresent()) {
            return Optional.ofNullable(state().lastOkAt());
        }
        Instant now = clock.instant().plusSeconds(60); // the second one within a second is named a second later
        return copies().stream().map(Copy::madeAt).filter(moment -> !moment.isAfter(now)).findFirst();
    }

    /** Whether one is due today: on whole days, so a run that starts a minute earlier than yesterday's still counts as a day later. A folder without a copy is due. */
    boolean due() {
        BackupPlan plan = settings.backup();
        if (!plan.on()) {
            return false;
        }
        return lastGood().map(last -> !LocalDate.ofInstant(last, clock.getZone()).plusDays(plan.days()).isAfter(LocalDate.now(clock))).orElse(true);
    }

    @Override
    public void afterDailyRun() {
        if (due()) {
            Optional<Reason> failed = make();
            State state = state();
            if (failed.isPresent() && state.failingSince() != null) {
                tell.accept(state.failingSince());
            }
        }
    }

    /** Makes one now, whatever is due. Empty when it went well, else why not; the outcome is stored either way. */
    public synchronized Optional<Reason> make() {
        Reason failed = null;
        try {
            Path folder = folder();
            Instant moment = clock.instant();
            while (Files.exists(target(folder, moment))) {
                moment = moment.plusSeconds(1); // two in one second: a file is never overwritten
            }
            Path target = target(folder, moment);
            requireRoom(folder);
            backups.backupTo(target);
            try {
                readBack(target);
            } catch (RuntimeException e) {
                Files.deleteIfExists(target); // it must not count as a copy, nor push a good one out
                throw e;
            }
            prune(folder, target);
        } catch (FolderException e) {
            failed = e.reason;
        } catch (BackupException e) {
            failed = Reason.FAILED;
        } catch (IOException | RuntimeException e) {
            failed = Reason.FAILED;
        }
        String now = clock.instant().toString();
        if (failed == null) {
            jdbc.sql("update automatic_backup_state set last_ok_at = ?, failing_since = null, failed_at = null, failed_reason = null where id = 1").param(now).update();
            return Optional.empty();
        }
        jdbc.sql("update automatic_backup_state set failing_since = coalesce(failing_since, ?), failed_at = ?, failed_reason = ? where id = 1")
                .params(now, now, failed.name()).update();
        return Optional.of(failed);
    }

    /** Reads the new copy back from the disk; a test makes it fail. */
    void readBack(Path file) {
        backups.requireWhole(file);
    }

    /** The folders the machine empties by itself; a test names another one. */
    List<Path> emptied() {
        return TEMPORARY;
    }

    /** The bytes that are free where the folder is; a test makes it full. */
    long free(Path folder) throws IOException {
        return Files.getFileStore(folder).getUsableSpace();
    }

    /** Filling the disk would stop the app itself, when it is the disk of the data. A copy is packed, so the size of the database is more than it needs. */
    private void requireRoom(Path folder) throws IOException {
        Path database = dataFolder.resolve(DataFolder.DATABASE_FILE);
        long free = free(folder);
        if (free > 0 && Files.exists(database) && free < Files.size(database)) { // some file systems do not know, and say 0
            throw new FolderException(Reason.NO_ROOM);
        }
    }

    private static Path target(Path folder, Instant moment) {
        return folder.resolve(PREFIX + BackupService.stamp(moment) + ".zip");
    }

    /**
     * After the owner changed the plan. Another folder, or switching it on, starts again: an old failure says nothing about it. Anything else leaves a failure as it is.
     *
     * @return whether a copy should be made now, so that the owner sees at once that it works
     */
    public boolean planChanged(BackupPlan before) {
        BackupPlan after = settings.backup();
        boolean another = !Objects.equals(before.folder(), after.folder());
        if (!another && (before.on() || !after.on())) {
            return false;
        }
        startAgain(another ? null : state().lastOkAt());
        return after.on();
    }

    /** How many copies are kept now, to hand to {@link #restored}; empty when the database cannot say, because a restore must go on then. */
    public OptionalInt kept() {
        try {
            return OptionalInt.of(settings.backup().keep());
        } catch (RuntimeException e) {
            return OptionalInt.empty();
        }
    }

    /** After a restore brought the plan and the state of another day: fewer copies to keep would delete some just when they may be needed, so the larger number stays. */
    public void restored(OptionalInt keptBefore) {
        BackupPlan plan = settings.backup();
        if (keptBefore.orElse(0) > plan.keep()) {
            settings.setBackup(new BackupPlan(plan.every(), keptBefore.getAsInt(), plan.folder()));
        }
        startAgain(lastGood().orElse(null));
    }

    private void startAgain(Instant lastOk) {
        jdbc.sql("update automatic_backup_state set since = ?, last_ok_at = ?, failing_since = null, failed_at = null, failed_reason = null where id = 1")
                .params(Arrays.asList(clock.instant().toString(), lastOk == null ? null : lastOk.toString())).update();
    }

    // ----- the folder

    private static final class FolderException extends RuntimeException {

        private final Reason reason;

        FolderException(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    /** The folder the copies go to, which is there and can be written to. Only the one of the app itself is created. */
    private Path folder() throws IOException {
        String named = settings.backup().folder();
        if (named == null) {
            Path own = dataFolder.resolve(DEFAULT_FOLDER);
            if (!Files.isDirectory(own)) {
                try {
                    Files.createDirectory(own, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                } catch (UnsupportedOperationException e) {
                    Files.createDirectory(own);
                }
            }
            return own;
        }
        Optional<Reason> refused = check(named);
        if (refused.isPresent()) {
            throw new FolderException(refused.get());
        }
        return Path.of(named);
    }

    /** What is wrong with a folder the owner typed; empty when copies can go there. */
    public Optional<Reason> check(String typed) {
        Path folder;
        try {
            folder = Path.of(typed);
        } catch (InvalidPathException e) {
            return Optional.of(Reason.NO_PATH);
        }
        if (!folder.isAbsolute()) {
            return Optional.of(Reason.NO_PATH);
        }
        if (!Files.isDirectory(folder)) {
            return Optional.of(Reason.FOLDER_MISSING);
        }
        try {
            Path real = folder.toRealPath();
            Path data = dataFolder.toRealPath();
            boolean ofTheApp = real.equals(data) || real.startsWith(data) && !real.startsWith(data.resolve(DEFAULT_FOLDER)); // secrets, and the scratch folder that is emptied
            for (Path emptied : emptied()) { // the service has its own, which goes when it stops; with the data itself in it, this is a test or a demo
                if (real.startsWith(emptied) && !data.startsWith(emptied)) {
                    return Optional.of(Reason.FOLDER_TEMPORARY);
                }
            }
            return ofTheApp || !Files.isWritable(real) ? Optional.of(Reason.FOLDER_REFUSED) : Optional.empty();
        } catch (IOException e) {
            return Optional.of(Reason.FOLDER_REFUSED);
        }
    }

    /** Whether the copies stand on the disk of the data itself, so a broken disk takes both; empty when that cannot be told. */
    public Optional<Boolean> onTheSameDisk() {
        try {
            String named = settings.backup().folder();
            return Optional.of(named == null || Files.getFileStore(Path.of(named)).equals(Files.getFileStore(dataFolder)));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    // ----- the copies

    /** The copies in the folder, newest first; none when the folder cannot be read. */
    public List<Copy> copies() {
        try {
            return copies(Path.of(folderText()));
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private String folderText() {
        String named = settings.backup().folder();
        return named == null ? dataFolder.resolve(DEFAULT_FOLDER).toString() : named;
    }

    private static List<Copy> copies(Path folder) throws IOException {
        List<Copy> copies = new ArrayList<>();
        if (Files.isDirectory(folder)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, file -> OURS.matcher(file.getFileName().toString()).matches() && Files.isRegularFile(file))) {
                for (Path file : files) {
                    String name = file.getFileName().toString();
                    copies.add(new Copy(name, BackupService.moment(name.substring(PREFIX.length(), name.length() - ".zip".length())), Files.size(file)));
                }
            }
        }
        copies.sort(Comparator.comparing(Copy::name).reversed()); // the name is the moment
        return copies;
    }

    /** The newest stay, as many as the owner keeps; the half file of a run that was cut off goes too. Whatever is not named by this class is not looked at. */
    private void prune(Path folder, Path made) throws IOException {
        List<Path> others = copies(folder).stream().map(copy -> folder.resolve(copy.name())).filter(file -> !file.equals(made)).toList(); // the new one stays, also with a wrong clock
        List<Path> old = new ArrayList<>(others.stream().skip(settings.backup().keep() - 1L).toList());
        try (DirectoryStream<Path> halves = Files.newDirectoryStream(folder, file -> HALF.matcher(file.getFileName().toString()).matches())) {
            halves.forEach(old::add);
        }
        for (Path file : old) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                continue; // the new one is there, so this is no failed backup; the next run tries again
            }
        }
    }

    /** Checks one of the copies for a restore, like an uploaded file. Only a name from {@link #copies} is taken, so nothing else on the disk can be read. */
    public RestorePlan stage(String name) {
        if (copies().stream().noneMatch(copy -> copy.name().equals(name))) {
            throw new BackupException(BackupException.Reason.UNKNOWN_UPLOAD, "That copy is gone.");
        }
        return backups.stage(Path.of(folderText()).resolve(name));
    }
}
