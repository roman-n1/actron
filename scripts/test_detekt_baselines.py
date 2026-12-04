"""Contract tests for the debt ratchet, independent of Kotlin finding spelling."""
import importlib.util
from html import escape
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location(
    "baseline_guard", Path(__file__).with_name("check-detekt-baselines.py")
)
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


def baseline(*findings, manual=""):
    return (
        "<SmellBaseline><ManuallySuppressedIssues>" + manual
        + "</ManuallySuppressedIssues><CurrentIssues>"
        + "".join(f"<ID>{escape(finding)}</ID>" for finding in findings)
        + "</CurrentIssues></SmellBaseline>"
    )


class BaselineRatchetTest(unittest.TestCase):
    def test_removing_resolved_debt_is_allowed(self):
        self.assertEqual(set(), guard.additions(baseline("old", "resolved"), baseline("old")))

    def test_new_debt_is_rejected(self):
        self.assertEqual({("CurrentIssues", "new")}, guard.additions(baseline("old"), baseline("old", "new")))

    def test_manual_suppression_cannot_hide_new_debt(self):
        self.assertEqual(
            {("ManuallySuppressedIssues", "new")},
            guard.additions(baseline(), baseline(manual="<ID>new</ID>")),
        )

    def test_new_module_must_start_clean(self):
        self.assertEqual(set(), guard.additions(baseline(), baseline()))
        self.assertTrue(guard.additions(baseline(), baseline("new module debt")))


class AuthorizedStoreContractRelocationTest(unittest.TestCase):
    path = "config/detekt/baselines/actron-statechart.xml"
    pairs = (
        ("TooManyFunctions:InvokedMachineStore.kt:InvocationStoreImpl<PC : Any, PA : Action, PCMD : Any, PE : Event, CC : Any, CA : Action, CCMD : Any, CE : Event> : InvokedMachineStoreStoreLifecycle",
         "TooManyFunctions:InvokedMachineStore.kt:InvocationStoreImpl<PC : Any, PA : Action, PCMD : Any, PE : Event, CC : Any, CA : Action, CCMD : Any, CE : Event> : InvokedMachineStore"),
        ("TooManyFunctions:MachineStore.kt:MachineStoreImpl<C : Any, A : Action, CMD : Any, E : Event> : MachineStoreStoreInternalApiStoreLifecycle",
         "TooManyFunctions:MachineStore.kt:MachineStoreImpl<C : Any, A : Action, CMD : Any, E : Event> : MachineStoreStoreInternalApi"),
    )

    def test_exact_authorized_identifiers_are_allowed(self):
        for old, new in self.pairs:
            self.assertEqual(set(), guard.additions(baseline(old), baseline(new), self.path))

    def test_other_debt_and_retained_old_identifiers_are_rejected(self):
        for old, new in self.pairs:
            self.assertEqual({("CurrentIssues", "new debt")}, guard.additions(baseline(old), baseline(new, "new debt"), self.path))
            self.assertEqual({("CurrentIssues", new)}, guard.additions(baseline(old), baseline(old, new), self.path))
            self.assertEqual({("CurrentIssues", new)}, guard.additions(baseline(), baseline(new), self.path))
            self.assertEqual({("CurrentIssues", new)}, guard.additions(baseline(old), baseline(new), "other.xml"))


class ConsolidationTest(unittest.TestCase):
    def test_only_existing_debt_from_removed_module_can_move(self):
        for module in ("actron-core", "actron-logging"):
            with self.subTest(module=module):
                old = f"config/detekt/baselines/{module}.xml"
                original = {old: baseline("existing")}
                self.assertEqual(
                    {("CurrentIssues", "existing")},
                    guard.retired_entries("actron-statechart", original, set(), original.__getitem__),
                )
                self.assertFalse(guard.retired_entries("actron-statechart", original, {old}, original.__getitem__))
                self.assertFalse(guard.retired_entries("actron-compose", original, set(), original.__getitem__))
                self.assertFalse(guard.retired_entries("actron-statechart", {}, set(), original.__getitem__))


if __name__ == "__main__":
    unittest.main()
