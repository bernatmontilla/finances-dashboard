package finances.sync;

/** Something the daily run does last, when the banks and the other sources had their turn. It must not throw; the run catches it if it does. */
public interface AfterDailyRun {

    void afterDailyRun();
}
