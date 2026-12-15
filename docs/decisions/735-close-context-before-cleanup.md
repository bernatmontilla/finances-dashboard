# A test's data folder is deleted after its context is closed (#735)

- Problem: `DemoBankFlowTest.cleanUp` walked the temporary data folder while the Spring context, and
  with it SQLite, was still open. SQLite creates and removes `finances.db-wal` and `finances.db-shm`
  whenever a connection opens and closes, so the walk failed with `NoSuchFileException` (#735), and
  after #778 made that tolerant, with `DirectoryNotEmpty` (a file written after the walk had passed).
- Decision: order, not tolerance. The folder is deleted only after the context is closed, and every
  exception of the delete propagates: a file that is left over or vanishes after the close is a real
  fault (owner's instruction on the issue).
- How: `src/test/java/finances/testing/TemporaryDataFolder` (test scope, not in the jar).
  - `create(prefix)`: the new temporary folder.
  - `delete(folder)`: `Files.walkFileTree`, `Files.delete` everywhere, nothing ignored except a folder
    that is not there.
  - `closeThenDelete(context, folder)`: for a test that starts the application itself.
  - `RemovedAfterTheContext`: a JUnit extension for `@SpringBootTest` classes. It reads the class's
    `private static final Path DATA`, and refuses a folder that is not a `finances-test*` folder under
    the system temporary folder, and a class without `@DirtiesContext`.
- Why an extension and not an `@AfterAll`: the class's own `@AfterAll` runs while the context is open,
  and `SpringExtension.afterAll` still asks for the context afterwards. A first attempt closed the
  context inside the `@AfterAll` (with the context as an `@Autowired` parameter), and every such class
  failed in Spring's own `afterTestClass` with "LifecycleProcessor not initialized". The extension is
  declared above `@SpringBootTest`, so JUnit runs its `afterAll` after Spring's, and `@DirtiesContext`
  makes Spring close the context in that step. Checked in the test output: the shutdown line comes
  before the delete.
- Applied to the four classes of `finances.dev` that had the pattern: `DemoBankFlowTest`,
  `DemoDataTest`, `DemoPartsRouteTest`, `PartsPageTest`. `DemoDataTest` keeps its private `delete` for
  the folders of the demo's own process, deleted after that process has ended (no race).
- Left for #782: the same change for the `finances/web` test classes and `BankHarness` (`risk:high`
  paths, so a PR of its own), and a guard test against `Files.walk(DATA)` in an `@AfterAll`.
