---
name: actron-egm
description: Route changes to Actron itself through Elephant-Goldfish Model (EGM), with Actron engineering standards, TDD+M and platform evidence. Use for repository development, not ordinary consumer-library usage.
---

# EGM in Actron

[AGENTS.md](../../AGENTS.md) defines mandatory engineering rules. EGM defines the
development process. Follow the actual installed [EGM skills](https://egm.dev/skills/),
not a rewritten local copy. Select `/egm` or the harness equivalent; resume the active
phase, rather than starting a new workflow for every follow-up. If the official
plugin is not available, use its [installation guide](https://egm.dev/install/).
Do not install plugins or change other projects or global agent settings without approval.

## Choose a workflow

| Task | EGM route |
| --- | --- |
| Focused bug, bounded refactor, localized code or documentation adjustment | `egm-lite`: intake → checklist → optional spec review as appropriate to the actual skill → approved implementation → independent diff review / triage |
| New module, public API, StateChart/runtime semantics, concurrency, persistence, platform port, security boundary, substantial feature | `egm-brainstorm` → `egm-draft` → `egm-review` → `egm-resolve` as required → approved implementation and verification |
| Review an existing design, compare spec and code | `egm-review`, `egm-review-loop`, or `egm-drift-report` for the relevant artifact |
| Document an existing subsystem | `egm-bootstrap` when needed; preserve existing documentation and ADRs |

Default format: built-in EGM **classic**, detected by root `docs/designs/`.
Do not create a custom Format Module. Run from the repository root; the supported
`EGM artifact directory: .egm/scratch` setting in AGENTS.md locates scratch briefs,
drafts and reports outside the canonical design directory.
New full designs go under
[docs/designs](../../docs/designs/README.md); existing contracts under
[doc/internal](../../doc/internal/README.md) remain valid. Respect the active
skill's artifact and approval gates. In Lite, `checklist` does not authorize
`exec`/Proceed; do not skip the explicit execution approval. A user-approved plan is not permission
to publish or merge. For trivial information-only questions, apply
[critical-thinking](../critical-thinking/SKILL.md) without starting a change workflow.

## Actron extension points

1. **Elephant:** before drafting/checklist, read the relevant zone skills and
   [engineering standard](references/engineering-standard.md). Include the actual
   task-specific requirements and acceptance evidence in the artifact itself.
   Explain WHY the chosen boundary, alternatives, allowed states and failure cases.
2. **Goldfish:** keep upstream strategic, comprehension, critic and readiness stages.
   Review with no inherited conversation or private rationale; the comprehension
   stage receives only the designated document, so missing requirements belong in the document.
   Some harnesses automatically inject repository instructions even into fresh contexts;
   do not claim those are excluded unless verified. No recursive workflow from Goldfish.
   In Lite include concrete Actron criteria in the checklist supplied to the
   spec/diff reviewer. The task's baseline files are an explicit read-only scope.
3. **Custom review:** for full designs use the upstream
   [custom review](https://egm.dev/skills/egm-review-loop/) alongside the ordinary
   critic/readiness stages. Configure its actual `Reviewers`, `Standards`,
   `GoldfishContext` fields as described in
   [the Actron reviewer](references/actron-reviewer.md#configuration).
   This is an additive domain review, not a replacement for upstream standards
   or the zero-context comprehension test.
4. **Implementation:** use [testing-strategy](../testing-strategy/SKILL.md),
   [static-analysis](../static-analysis/SKILL.md) and relevant module skills.
   Execute only approved work, TDD+M and the affected platform/API/consumer checks.
   Include exact evidence, failures and limitations; resolve findings through the
   actual EGM resolution/approval mechanism. Keep docs, skills and capability map
   in sync. Treat a clean review as feedback, not proof.

If an installed harness lacks independent fresh-context reviewers, report the
missing capability and follow the selected EGM skill's permitted fallback/stop
rules. Never claim a Goldfish review from self-review. If EGM itself is absent,
prepare a bounded intake and identify the missing capability; do not silently
substitute a different development methodology.

## Completion evidence

Record the task scope, baseline and final revision, decisions/approval state,
observable acceptance scenarios, RED/GREEN/M outcomes where applicable,
actual platform and CI status, and unresolved findings. Use links to review
artifacts and the PR, not undocumented chat decisions. Keep existing PR
and branch-protection rules. A failed, cancelled or not-run check is not green.
