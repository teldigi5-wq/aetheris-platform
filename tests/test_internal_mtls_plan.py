"""Internal mTLS plan: the design document must exist, stay honest and stay staged.

This is a documentation gate, not an implementation claim. The README checklist
item stays unchecked until a stage is implemented and proven in CI.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PLAN = ROOT / "docs" / "security" / "INTERNAL_MTLS_PLAN_20261228.md"


class InternalMtlsPlanTests(unittest.TestCase):
    def setUp(self):
        self.assertTrue(PLAN.is_file(), "docs/security/INTERNAL_MTLS_PLAN_20261228.md is missing")
        self.text = PLAN.read_text(encoding="utf-8")

    def test_plan_has_the_required_sections(self):
        for heading in (
            "## Where we are",
            "## What mTLS adds, and what it does not replace",
            "## Edges to protect",
            "## Staged rollout",
            "## Exit criteria for every stage",
            "## What stays NO_GO",
        ):
            self.assertIn(heading, self.text)

    def test_plan_is_grounded_in_the_existing_prototypes(self):
        for evidence in (
            "RuntimeExchangeGatewayWorkloadPolicy",
            "RealIdentityHttpsMutualTlsWorkloadTest",
            "S0_E6H_INTERNAL_GATEWAY_MTLS_WORKLOAD_GATE_20261030.md",
            "S0_E6I_REAL_IDENTITY_HTTPS_MTLS_LAB_20261030.md",
        ):
            self.assertIn(evidence, self.text)

    def test_plan_names_the_plain_http_gateway_routes_it_would_replace(self):
        for uri in ("http://identity-service:8082", "http://user-service:8081", "http://audit-service:8083"):
            self.assertIn(uri, self.text)

    def test_plan_makes_no_production_or_enforcement_claim(self):
        lowered = self.text.lower()
        for banned in ("production-ready", "is enforced in production", "fully mtls", "zero trust achieved"):
            self.assertNotIn(banned, lowered)
        self.assertIn("NO_GO", self.text)
        self.assertRegex(self.text, r"mTLS does not replace (the )?JWT")

    def test_every_stage_has_exit_criteria_and_a_failing_first_proof(self):
        stages = re.findall(r"^### Stage ([A-F])\b", self.text, flags=re.M)
        self.assertEqual(stages, ["A", "B", "C", "D", "E", "F"])
        self.assertGreaterEqual(self.text.count("Failing-first proof:"), 6)

    def test_readme_checklist_item_stays_open_until_every_stage_ships(self):
        # Stages A to C are delivered (listed as delivered opt-in work), but the whole path,
        # including datastores, rotation and the AI runtime edge, is not, so the item stays open.
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("- [ ] Internal mTLS between services", readme)
        self.assertNotIn("- [x] Internal mTLS between services", readme)


if __name__ == "__main__":
    unittest.main()
