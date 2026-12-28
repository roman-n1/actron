# Skills for your AI

The [capability map](../doc/guides/capabilities.md) connects developer tasks to runnable
examples and skill entry points, with version and evidence limits.

Repository-maintained Agent Skills for working with Actron. The instructions are in English
so they can be reused across teams; agents can answer in the user's language.

| Skill | Use it for |
|---|---|
| [actron-model](actron-model/SKILL.md) | Choose modules, describe typed machines, wire execution and UI |
| [actron-minimize](actron-minimize/SKILL.md) | Reduce invalid combinations, preserve behavior, review reachability and equivalence |
| [actron-migrate](actron-migrate/SKILL.md) | Find a machine in an existing feature, plan adoption, or implement one slice |
| [actron-test](actron-test/SKILL.md) | Virtual-time scenarios, scripted commands, coverage and regression tests |
| [actron-inspect](actron-inspect/SKILL.md) | Graph diagnostics, recordings, replay, checkpoints and causal traces |

## Developing Actron itself

[actron-egm](actron-egm/SKILL.md) is the repository's autonomous EGM adaptation,
not an extra runtime skill for consumer apps. It uses context-aware planning,
independent risk-based review and evidence-driven resolution, with Actron's
[engineering review standard](actron-egm/references/engineering-standard.md)
and [AGENTS.md](../AGENTS.md). Use existing [designs and ADRs](../doc/internal/README.md)
rather than maintaining a second specification system. The independently updated
[upstream EGM plugin](https://egm.dev/) is optional for explicit formal reviews;
this repository neither forks its skills nor installs it globally.

## Using the library skills

Each directory contains a portable `SKILL.md` and optional Codex UI metadata. These are
source-controlled instructions, not runtime dependencies, plugins or a background agent.

To use without installation, ask your agent to read the desired `skills/<name>/SKILL.md`
in this checkout. For agents with skill discovery, install or link each skill directory
using that agent's supported skill location. Keep the optional `references/` directory
with its skill. Merely cloning this repository does not guarantee automatic discovery.
Codex can discover the Actron skills directly from this checkout through the
project-local links in `.agents/skills/`. Use `$actron-migrate` to trace a feature and
plan a slice, `$actron-model` for the Kotlin DSL, `$actron-minimize` for state-space design,
`$actron-test` for a regression test, and `$actron-inspect` for the exported graph
or recording. The [Machine testing quick start](../actron-test/statechart-testing.md#quick-start-test-the-machine-the-app-runs)
is the shared starting point for developers and agents.
Outside the Actron checkout, copy the real directory for each skill you want from
`skills/` into your project's `.agents/skills/` directory. Do not copy the relative
links. Keep each `SKILL.md` and its accompanying files together. For example,
copy `skills/actron-test/` and invoke `$actron-test` in the consumer project. The
skill will use the guide for the Actron version your app resolves and run the
app's own test task.

For example: “Use `$actron-migrate` to inspect our chat forwarding component.
Show the proposed phases and transitions and what should stay in Decompose
or Paging. Plan only.” To request code, ask it to implement and test the first slice.

No global agent configuration or credentials are installed by this project.

The skills intentionally check the current checkout's API before suggesting code. Features
can differ between main, release tags and development branches. Update the relevant skill
alongside API changes, and keep executable examples in Kotlin tests rather than duplicating
large samples in these files.
