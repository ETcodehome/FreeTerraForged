# Project Guidelines for AI Agents

## 1. Cross-Platform Portability (Strict Requirement)
FreeTerraForged is a cross-platform Minecraft mod targeting **Linux**, **macOS**, and **Windows**. Every line of code, test case, script, and configuration must build, test, and execute cleanly across all three operating systems.

### Absolute Prohibitions:
- **NO Windows Drive Letters**: Never hardcode `C:`, `D:`, or any drive letter prefix in source or test code.
- **NO Hardcoded User Home Paths**: Never include `/Users/<username>`, `/home/<username>`, `C:\Users\...`, `AppData`, or machine-specific directories.
- **NO Hardcoded Backslashes in Path Strings**: Always use `java.nio.file.Path`, `Path.of(...)`, or `/` separators.
- **NO Agent-Specific Artifact Paths in Code**: Never bake assistant conversation IDs, `.gemini`, `.cursor`, `.agent`, or assistant-internal artifact folders into Java source, tests, or Gradle files.

## 2. Test Artifacts & Report Standards
- Automated tests that generate debug images, heightmaps, relief maps, or validation reports must output to the standard project build directory:
  `Path.of("build", "reports", "preset-test-heightmaps")`
- Support dynamic overrides in the following order:
  1. System property: `System.getProperty("freeterraforged.test.heightmap.dir")`
  2. Environment variable: `System.getenv("FTF_TEST_OUTPUT_DIR")`
  3. Default fallback: `Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize()`
- When an AI agent needs to inspect or display generated images/reports in chat, the agent must read or copy them from the project's `build/reports/...` directory using its own workspace tools, **never** by hardcoding its internal conversation paths into the Java codebase.

## 3. Pre-Commit / Build Verification
Before completing any task:
1. Run `git grep -P '"[A-Za-z]:[/\\]"'` and `git grep -P '"[/\\](Users|home)[/\\]"'` to verify zero hardcoded paths exist.
2. Run `./gradlew checkPathPurity` to verify zero OS-specific paths exist across all sources.
3. Run `./gradlew test` (or `./gradlew check`) for fast everyday verification (~30s test execution).
4. For complete unit and extended test coverage, run `./gradlew testAll`.
5. For exhaustive full-stack verification (path purity + all unit/extended tests + Fabric/NeoForge headless servers + HTML report), run `./gradlew testEverything`.

---

## 4. Automated Testing Structure & CI/CD Pipeline

FreeTerraForged utilizes a two-tier automated verification architecture combining lightweight unit tests with comprehensive headless server system tests across both Fabric and NeoForge mod loaders, unified under the `testEverything` omnibus task.

```
                    ┌───────────────────────────────────────────────┐
                    │               Developer / PR Push             │
                    └───────────────────────┬───────────────────────┘
                                            │
                                            ├──────────────────────────────────────────────────────┐
                                            │                                                      │
                                            ▼                                                      ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐ ┌───────────────────────────┐
│ Tier 1: Automated Unit & Extended Tests                                                │ │ Omnibus Verification      │
│ - Standard Unit Tests: `./gradlew test` (fast suite, ~30s execution, skips heavy tests) │ │ `./gradlew testEverything`│
│ - Extended Tests: `./gradlew testExtended` (benchmark & heavy visual tests)            │ │ Runs Tier 1 (testAll)     │
│ - Full Suite: `./gradlew testAll` (runs all tests for complete test coverage)          │ │ + Tier 2 (both loaders)   │
│ - Pre-check: `checkPathPurity` (blocks hardcoded OS/user paths)                         │ │ + generates HTML report   │
│ - Finalizer: `archiveUnitTestReport` -> `build/reports/.../unit_tests_report.txt`      │ └───────────────────────────┘
└───────────────────────────────────────────┬────────────────────────────────────────────┘
                                            │
                                            ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐
│ Tier 2: Headless System Tests (`:fabric:runPresetTest` & `:neoforge:runPresetTest`)     │
│ - Dedicated server bootstrap via `runPresetTestServer`                                 │
│ - Server tick hook: `PresetValidationRunner.runAllTests(server)`                       │
│ - Watchdog thread monitoring timeouts and deadlocks                                   │
│ - Outputs: `suite_summary_<loader>_<timestamp>_report.txt`, visual PNGs, local HTML   │
└───────────────────────────────────────────┬────────────────────────────────────────────┘
                                            │
                                            ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐
│ GitHub Actions CI/CD Pipeline (`verify-pr.yml` -> `publish-verification.yml`)          │
│ 1. Triggered on PR label: `verify-build` (invalidated on push by `reset-label.yml`)    │
│ 2. Parallel Matrix Execution: runs Fabric & NeoForge runners in parallel               │
│ 3. Artifact Consolidation & Asset Publishing to orphan branch `verification-assets`   │
│ 4. Token Assertion Gatekeeper: validates all `baseTestTokens` ran on both loaders      │
│ 5. Automated PR comment with executive summary table, diagnostics, and visual relief   │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

### 4.1 Tier 1: Automated Unit & Extended Tests (`:common:test`, `:common:testExtended`, `:common:testAll`)
- **Location**: `common/src/test/java/etcodehome/freeterraforged/...`
- **Execution**:
  - **Standard Fast Tests** (`./gradlew test` or `./gradlew :common:test`): Fast, isolated regression tests (~30s runtime). Automatically runs during `./gradlew check` and `./gradlew build`. Excludes long-running and benchmark suites so everyday builds remain fast.
  - **Extended & Benchmark Tests** (`./gradlew testExtended` or `./gradlew :common:testExtended`): Long-running integration, visual artifact generation, and benchmark tests (e.g., `RiverPerformanceBenchmarkTest`, `TriSubdivisionTest`, `LakeElevationTest`).
  - **Complete Test Coverage** (`./gradlew testAll` or `./gradlew :common:testAll`): Runs the entire test suite (standard + extended) for full regression coverage.
  - **Targeted Single Tests**: Running with `--tests` (e.g., `./gradlew :common:test --tests "TriSubdivisionTest"` or running directly from an IDE) automatically bypasses exclusions, allowing any test to be executed directly.
- **Reporting Pipeline**:
  - Gradle task `archiveUnitTestReport` parses JUnit XML files across all test result trees (`common/build/test-results/**/TEST-*.xml`) and aggregates deduplicated outcomes into `build/reports/preset-test-heightmaps/unit_tests_report.txt`.
  - In headless system runs, `PresetValidationRunner.writeSuiteSummaryReport` ingests `unit_tests_report.txt`, namespacing each unit test as `unitTest.<Class>.<method>.<loader>` so unit tests are displayed alongside system tests in reports.

### 4.2 Tier 2: Headless Preset & Worldgen System Tests
- **Location**: Implemented in [PresetValidationRunner.java](file:///C:/Modding/MC/FreeTerraForged/common/src/main/java/etcodehome/freeterraforged/test/PresetValidationRunner.java).
- **Execution**: Run via `./gradlew :fabric:runPresetTest` or `./gradlew :neoforge:runPresetTest` (or `./gradlew runPresetTest` for both).
- **Mechanism**:
  - Starts a headless dedicated server using Loom's `runPresetTestServer` task.
  - `MixinMinecraftServer` hooks `onServerTick`, invoking `PresetValidationRunner.runAllTests(server)`.
  - A background `TestWatchdog` thread monitors execution, dumping thread stack traces and generating a timeout report if any stage hangs.
  - Generates shaded relief maps, raw heightmaps, and text diagnostics into `build/reports/preset-test-heightmaps/`.
  - `LocalTestReportGenerator.generate(...)` automatically builds a paired offline HTML report with tabs and visual inspections.

### 4.3 Omnibus Task: `testEverything`
- **Command**: `./gradlew testEverything`
- **Purpose**: Exhaustive single-command verification that runs the entire test suite across all tiers in deterministic order:
  1. `checkPathPurity`: Verifies zero hardcoded OS paths across all sources.
  2. `:common:testAll`: Runs the entire unit and extended/benchmark test suite.
  3. `archiveUnitTestReport`: Aggregates all JUnit XML results into `build/reports/preset-test-heightmaps/unit_tests_report.txt`.
  4. `:fabric:runPresetTestServer`: Bootstraps Fabric dedicated server, executes preset validation routines, generates shaded relief maps, and records test outcomes.
  5. `:neoforge:runPresetTestServer`: Sequentially bootstraps NeoForge dedicated server, executes preset validation routines, and generates shaded relief maps.
  6. `generatePresetTestReport`: Generates the paired offline HTML report (`build/reports/preset-test-heightmaps/index.html`) combining unit test results and visual inspections.

### 4.4 Requirements for Adding New Tests

#### Adding a Unit or Extended Test:
1. Place the test class under `common/src/test/java/etcodehome/freeterraforged/...`.
2. Use standard JUnit 5 annotations (`@Test`, `@DisplayName`, `@BeforeAll`).
3. If the test outputs images or reports, resolve the output directory dynamically using `resolveOutputDir()` defaulting to `Path.of("build", "reports", "preset-test-heightmaps")`.
4. **Test Duration & Segregation**:
   - If the test is fast (<1-2 seconds) and has no heavy benchmark or visual loop, leave it untagged to run as part of the default `./gradlew test` suite.
   - If the test is long-running (>5 seconds), generates multiple large visual heightmaps, or measures performance benchmarks, tag the class with `@Tag("extended")` (and `@Tag("benchmark")` if applicable) and register its pattern in `extendedTestPatterns` inside `common/build.gradle`.
5. Run `./gradlew test` (or `./gradlew testExtended` / `./gradlew testAll`) to ensure it passes both the `checkPathPurity` check and the JUnit execution. It will automatically be archived into `unit_tests_report.txt`.

#### Adding a System Test (Headless Worldgen Integration):
When adding a new integration test to `PresetValidationRunner.java`:
1. **Implement the Test**:
   - Add the test routine inside `PresetValidationRunner.runAllTests(MinecraftServer server)`.
   - Update the watchdog state before starting:
     ```java
     currentTestName = "presetValidation.<testName>." + loader;
     watchdog.setStep(currentTestName);
     ```
   - Record the outcome in `testRecords`:
     ```java
     testRecords.add(new TestRecord(currentTestName, diagnosticNotes, passed, errorMessage));
     ```
2. **Follow Canonical Token Naming**:
   The test token MUST follow the structure:
   `presetValidation.<testName>.<loader>`
   where `<loader>` is either `fabric` or `neoforge`.

3. **MANDATORY: Register the Test in Expected Test Lists**:
   System test completeness is strictly verified by both the local report generator and the GitHub Actions CI pipeline. If a test is intended to be a permanent, mandatory part of the validation suite, you **MUST** register its base token (without the `.<loader>` suffix) in both locations:
   - **Local Report Generator**: Add the token string to `BASE_TEST_TOKENS` in [LocalTestReportGenerator.java](file:///C:/Modding/MC/FreeTerraForged/common/src/main/java/etcodehome/freeterraforged/test/LocalTestReportGenerator.java#L22-L38).
   - **CI Workflow Validator**: Add the token string to `baseTestTokens` in [.github/workflows/publish-verification.yml](file:///C:/Modding/MC/FreeTerraForged/.github/workflows/publish-verification.yml#L162-L175).

   > [!IMPORTANT]
   > The CI pipeline will explicitly fail if any token in `baseTestTokens` fails to execute on **both** `fabric` and `neoforge`. Keeping these lists synchronized ensures that test omissions or silent aborts are caught immediately.

### 4.5 Interaction with GitHub Actions CI/CD Pipeline

The pull request verification lifecycle is managed by three interacting workflows:

1. **Reset Verification on Push** ([reset-label.yml](file:///C:/Modding/MC/FreeTerraForged/.github/workflows/reset-label.yml)):
   - Listens to `pull_request_target` on `synchronize` (whenever new commits are pushed to an open PR).
   - Automatically strips the `verify-build` label from the PR to ensure unverified code changes cannot bypass testing.

2. **PR Preset Verification** ([verify-pr.yml](file:///C:/Modding/MC/FreeTerraForged/.github/workflows/verify-pr.yml)):
   - Triggered when a maintainer attaches the `verify-build` label to a PR.
   - Runs a parallel matrix job (`fabric` and `neoforge`) on `ubuntu-latest`.
   - Executes `./gradlew :${loader}:runPresetTest --no-daemon`.
   - Ingests `unit_tests_report.txt` and `suite_summary_${loader}_*.txt` to output a rich markdown step summary in GitHub Actions UI.
   - Uploads all generated heightmaps, relief maps, and text reports as workflow artifacts (`preset-test-artifacts-${loader}`).

3. **Publish Verification Report** ([publish-verification.yml](file:///C:/Modding/MC/FreeTerraForged/.github/workflows/publish-verification.yml)):
   - Triggered automatically when `PR Preset Verification` finishes (`workflow_run: completed`).
   - Downloads and consolidates artifacts from all parallel loader runners.
   - Pushes visual heightmap and relief map PNGs to an isolated `verification-assets` orphan branch under `pr-<PR_NUM>/` for permanent inline rendering.
   - **Enforces Gatekeeper Rules**:
     - Asserts that all `baseTestTokens` ran and passed on both loaders (`12 * 2 = 24` minimum).
     - Asserts zero test failures or watchdog timeouts.
     - Asserts unit test suite success (`unit_tests_report.txt`).
   - Publishes an executive summary table comment directly onto the PR discussion, complete with live embedded links to the generated relief maps.
   - Attaches either `verification-passed` or `verification-failed` labels to the PR.
