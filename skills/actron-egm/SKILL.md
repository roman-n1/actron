---
name: actron-egm
description: Drive autonomous Actron repository development using Elephant-Goldfish planning, risk-based independent review, Actron engineering standards and TDD+M evidence. Not for ordinary consumer-library usage.
---

# Actron EGM

[AGENTS.md](../../AGENTS.md) defines mandatory engineering rules. This is the
repository-owned adaptation of the [Elephant-Goldfish Model](https://egm.dev/):
an Elephant with the task context, independently initialized Goldfish reviewers,
evidence-led resolution and verification. It is the default process for Actron
development; continue autonomously within the user's authorized scope.

The official [EGM skills](https://egm.dev/skills/) remain unmodified and can be
installed or updated independently. Do not copy or fork their instructions.
Use the local orchestration below rather than invoking a gated upstream skill
and then skipping its required phases. If the user explicitly requests the
original EGM workflow, use its actual commands, format and approval rules.
Use [critical-thinking](../critical-thinking/SKILL.md) for information-only questions.

## One task, proportional review

| Risk | Artifact and review |
| --- | --- |
| Trivial: spelling, formatting, documentation link, mechanical edit with no semantic change | Existing file and precise diff; self-check plus appropriate validation. No mandatory fresh reviewer or new specification. |
| Normal: focused behavior fix, bounded refactor, test/CI/tooling change | Brief contract, boundaries, expected failure and verification in the task/PR or existing document. One focused fresh Goldfish reviews the resulting change, if available and authorized; review the plan first when an unresolved design risk warrants it. |
| High: new module, public API/ABI, state-machine semantics, concurrency, persistence, platform port, security boundary, substantial feature | Self-contained design in the existing contract/guide or design artifact. Fresh design review before implementation and fresh implementation review afterwards. Select only distinct review dimensions warranted by risk (e.g. state/ownership or platform/ABI); start with one focused reviewer per phase and add specialists for independent risks, not a fixed panel of seven. |

Classify by actual risk, not the size of the diff. Reclassify when a new
material risk appears. Existing design/ADR/guide files in
[doc/internal](../../doc/internal/README.md) and [the capability guides](../../doc/guides/capabilities.md)
remain authoritative. Update them in place. If there is no suitable owner for a
substantive new contract, add one design in `doc/internal/design/` or an ADR using
existing conventions, not a second specification system. Notes, checklist
and findings may live in the PR/task; avoid duplicate reports. The optional
upstream plugin can use the configured scratch directory `.egm/scratch` and an
explicit target path to an existing Markdown artifact.

## Autonomous cycle

1. **Elephant — understand and design.** Read relevant existing code and zone
   skills, then [engineering standard](references/engineering-standard.md).
   Define goal/non-goals, ownership, allowable states, failure modes, observable
   contract and exact acceptance tests. Explain consequential alternatives and
   trade-offs in the artifact itself. Choose the simplest sufficient artifact.
   For high risk, ensure a fresh reader can implement it without the drafting
   conversation; use design review before modifying code.
2. **Implement and verify.** Carry the task through without a separate
   confirmation between every phase when already authorized. Use
   [testing-strategy](../testing-strategy/SKILL.md), TDD+M, [static-analysis](../static-analysis/SKILL.md)
   and the relevant module/target checks. Test the production entry, real
   platform or consumer appropriate to the claim. Preserve all existing
   architecture, null safety, state minimization, invariants, API and CI rules.
3. **Goldfish — check independently.** Use a genuinely fresh reviewer when
   available and permitted, with [Actron persona](references/actron-reviewer.md)
   and [engineering standard](references/engineering-standard.md). Pass the
   self-contained design or exact diff, explicit baseline and relevant criteria,
   not the drafting transcript or the intended answer. A comprehension-only
   check reads the design alone; keep this distinct from code-aware review.
   A host may inject project instructions, so do not claim their exclusion
   absent evidence. A reviewer is read-only and does not start another workflow.
4. **Resolve and finish.** Verify findings against concrete evidence; fix
   material defects inside scope, run the affected tests, and re-review the
   affected findings if risk remains or contracts changed. One substantive clean
   pass is enough; do not require two clean rounds or artificially run five
   rounds. No universal review-round limit replaces the [actual blocker policy](../../AGENTS.md#блокеры).
   Discard irrelevant nits with rationale. A real blocker or unverified
   high-risk guarantee remains explicit; do not call it resolved merely because
   a reviewer or a budget ran out.

Continue independent, reversible work within authorization. Ask the owner only
for genuinely consequential unresolved product trade-offs, scope expansion,
irreversible actions, required external authorizations, or a blocker needing
their input. Ordinary task authorization does not authorize commit, push,
publication or merge beyond the user's instructions. Normal required CI and
branch protection stay intact.

## Independent reviewers and optional upstream tools

If no authorized fresh-context reviewer is available, record the independent
review as **not run**, continue safe implementation and ordinary verification,
and leave high-risk unresolved review evidence explicit before declaring ready.
Self-review is not Goldfish. Do not create a fixed set of reviewers or reports.

For an explicitly requested formal review, upstream
[Custom review](https://egm.dev/skills/egm-review-loop/) accepts Actron's reviewer
and standard via its documented [configuration](references/actron-reviewer.md#configuration).
Use the original EGM plugin's gates only when invoking that plugin; otherwise
its absence is not a blocker to the autonomous Actron workflow. Never override
or modify its skills. Installing a plugin, publishing or merging still follows
the user's authorization.

## Completion evidence

Keep a concise, durable record in the existing PR/task or design artifact:
scope and revision, material decisions, review scope/outcome and unresolved
findings, RED/GREEN/M evidence (including unrun/zero-applicable scopes), API,
platform/consumer and CI results applicable to the change. Link existing
artifacts; do not generate a separate report for every phase. Update affected
guides, skills and capability map when behavior changes. A failed, cancelled or
not-run check is not green; a clean review is feedback, not proof.
