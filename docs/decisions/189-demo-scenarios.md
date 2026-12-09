# #189: keep the demo folder, and fixed scenarios

Planning round 6 chose both (bundle #637). Test scope and the script only; the jar does not change.

- **`bash scripts/dev/demo.sh [port] [scenario] [--keep]`**, in any order, each at most once; anything else prints the usage and exits 2
  before a folder is made.
- **`--keep`** keeps the folder and prints its path on exit. It is still a **new** `mktemp` folder of this run: the script never takes a
  folder as an argument or from the environment (hard rule 1), and `DemoApplication` still refuses a folder that holds anything, so a kept
  folder cannot be started again, only looked at or deleted. It holds fictional data and a fictional token and key only.
- **Scenarios** (`DemoScenario`), each the full set with one change, made through the services and the fakes on this machine:
  - `full` (default): what the demo always showed.
  - `empty`: a fresh installation. Nothing is filled and no source is fetched; the fakes only stand ready.
  - `negative`: a private reservation of 10,000.00 that is already held back, far above the everyday balance, so Private free to spend is
    below zero on any day.
  - `stale`: after the full set, every source answers an error and the bank sync fails (`error-rate-limit`), so both headline numbers
    carry the stale mark, with the last good age shown (hard rule 9).
- `DemoApplication` takes the scenario as an optional third argument (a name it does not know exits with the refusal code before any
  folder is written).
- Tests: `DemoScenarioTest` starts the program in a process of its own for each scenario and reads the overview; it runs `demo.sh` against
  a stand-in `mvnw` in a temporary copy, so the script's arguments, `--keep` and the clean-up are checked without a build.
