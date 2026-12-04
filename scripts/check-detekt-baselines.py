#!/usr/bin/env python3
"""Reject baseline growth relative to a review base; allow the initial Detekt onboarding."""
import argparse
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree


# User-authorized relocation of the existing logging failure boundary, 2026-10-25.
# Exact module/section/ID pairs only: the source must disappear and no debt is added.
AUTHORIZED_RELOCATIONS = {
    "config/detekt/baselines/actron-logging.xml": (
        (
            ("CurrentIssues", "TooGenericExceptionCaught:Plugin.kt:<no name provided>$e: Exception"),
            ("CurrentIssues", "TooGenericExceptionCaught:LoggingDelivery.kt:LoggingDelivery$e: Exception"),
        ),
    ),
    # User-authorized identity-only update after removing StoreLifecycle, 2026-10-26.
    "config/detekt/baselines/actron-statechart.xml": (
        (("CurrentIssues", 'TooManyFunctions:InvokedMachineStore.kt:InvocationStoreImpl<PC : Any, PA : Action, PCMD : Any, PE : Event, CC : Any, CA : Action, CCMD : Any, CE : Event> : InvokedMachineStoreStoreLifecycle'), ("CurrentIssues", 'TooManyFunctions:InvokedMachineStore.kt:InvocationStoreImpl<PC : Any, PA : Action, PCMD : Any, PE : Event, CC : Any, CA : Action, CCMD : Any, CE : Event> : InvokedMachineStore')),
        (("CurrentIssues", 'TooManyFunctions:MachineStore.kt:MachineStoreImpl<C : Any, A : Action, CMD : Any, E : Event> : MachineStoreStoreInternalApiStoreLifecycle'), ("CurrentIssues", 'TooManyFunctions:MachineStore.kt:MachineStoreImpl<C : Any, A : Action, CMD : Any, E : Event> : MachineStoreStoreInternalApi')),
    ),
}


# Module consolidation moves only existing finding identities, from baselines that
# genuinely disappear. It does not authorize additions or reuse in a later PR.
CONSOLIDATED_BASELINES = {
    "actron-statechart": ("actron-core", "actron-observability"),
    "actron-test": ("actron-statechart-test", "actron-timetravel-test"),
    "actron-compose": ("actron-statechart-compose",),
    "actron-decompose": ("actron-decompose-session",),
}


def retired_entries(target, previous_paths, current_paths, read_previous):
    folder = "config/detekt/baselines"
    sources = (f"{folder}/{name}.xml" for name in CONSOLIDATED_BASELINES.get(target, ()))
    return {
        finding
        for source in sources
        if source in previous_paths and source not in current_paths
        for finding in entries(read_previous(source))
    }


def entries(xml):
    root = ElementTree.fromstring(xml)
    return {(section.tag, issue.text) for section in root for issue in section}


def additions(previous, current, relative=""):
    before = entries(previous)
    after = entries(current)
    added = after - before
    for source, target in AUTHORIZED_RELOCATIONS.get(relative, ()):
        if source in before and source not in after and target not in before:
            added.discard(target)
    return added


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="HEAD")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[1]

    def git(*arguments):
        return subprocess.run(
            ["git", *arguments], cwd=repo, capture_output=True, text=True, check=False
        )

    revision = git("rev-parse", "--verify", f"{args.base}^{{commit}}")
    if revision.returncode:
        sys.exit(f"Cannot resolve baseline review base {args.base}: {revision.stderr.strip()}")
    base = revision.stdout.strip()
    inventory = git("ls-tree", "-r", "--name-only", base, "config/detekt")
    if inventory.returncode:
        sys.exit(inventory.stderr)
    previous_paths = set(inventory.stdout.splitlines())
    if "config/detekt/detekt.yml" not in previous_paths:
        print("Initial Detekt onboarding: no previous debt inventory exists at the review base.")
        return

    def read_previous(relative):
        result = git("show", f"{base}:{relative}")
        if result.returncode:
            sys.exit(result.stderr)
        return result.stdout

    empty = "<SmellBaseline><CurrentIssues/></SmellBaseline>"
    violations = []
    paths = sorted((repo / "config/detekt/baselines").glob("*.xml"))
    current_paths = {path.relative_to(repo).as_posix() for path in paths}
    for path in paths:
        relative = path.relative_to(repo).as_posix()
        previous = read_previous(relative) if relative in previous_paths else empty
        transferred = retired_entries(path.stem, previous_paths, current_paths, read_previous)
        for section, finding in sorted(additions(previous, path.read_text(), relative) - transferred):
            violations.append(f"{relative}: {section}: {finding}")
    if violations:
        sys.exit("Detekt baselines may only shrink. New exceptions:\n" + "\n".join(violations))
    print("Detekt baselines have no new exceptions.")


if __name__ == "__main__":
    main()
