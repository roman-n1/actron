# JVM mutation testing

The existing JVM verification job in GitHub Actions checks new PIT mutants after
the ordinary tests. It uses JDK 21 for PIT, without changing the existing JDK 17
test lane or the native, JS, Wasm, Android and API checks. No runtime or published
artifact depends on PIT. The separate StateChart declaration-level
[`testMutations`](temporal-schedules-and-profiling.md#3-check-whether-tests-notice-a-broken-graph)
tool remains available on multiplatform tests.

From a committed checkout with Git history and JDK 21:

```sh
python3 scripts/mutation_diff.py --base origin/main --plan
python3 scripts/mutation_diff.py --base origin/main
python3 scripts/mutation_diff.py --pilot
```

The runner uses the merge base to select added and modified JVM Kotlin lines,
including commonMain compiled for JVM. Pure deletions check surviving adjacent
lines; removed files still require ordinary regression tests. It identifies the
actual compiled classes from JVM SourceFile and package, rather than guessing
class names from file names. It runs the owning module's JVM tests, then PIT
1.30.2 with Kotlin plugin 0.4.0 and DEFAULTS operators. XML and HTML reports are
under each selected module's `build/reports/pitest-diff/`, and CI uploads them
even if verification fails.

Every emitted applicable mutant must be KILLED; surviving, uncovered, timeout
and error outcomes fail the check. No score threshold or blanket allowance
masks survivors. A source file that produces no mutants fails selection
verification; zero applicable changed-line mutants (e.g. only comments changed)
is reported separately and is not evidence of mutation coverage. The complete
TransitionCoverage.kt pilot is checked when its production source, test or runner
changes, and on an explicit `--pilot` run. Documentation-only PRs with no JVM
mutation scope do not launch PIT.

Scope initially covers JVM Kotlin source sets of the eight JVM library modules
and Weather shared/debugTools. Platform-specific code, Android-only crash
adapter, desktop entry point and independent tooling/verification projects are
listed but not measured, as are Compose rendering bytecode methods containing
a Composer parameter. They remain subject to ordinary verification. Kotlin
Native, JS, Wasm and native runtime behavior are not measured by JVM PIT.
Unchanged legacy mutants remain visible in reports, but do not gate unrelated
changed lines. A mutation score is not a proof of global behavior; keep the
invariant, concurrency and real-target regression tests.

See [PIT CLI](https://pitest.org/quickstart/commandline/) and
[Kotlin plugin](https://github.com/dan323/pitest-kotlin-plugin) for the actual
runner and filter behavior.
