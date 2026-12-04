"""Access tokens default to 15 minutes (owner decision 2026-12-03).

Logout and refresh-token reuse revoke refresh sessions, but an access JWT
already issued stays valid until it expires. A 15-minute default bounds that
window. The 3600-second ceiling enforced by Identity and every verifier
(B62B/B62D) is unchanged; it is an outer limit, not the default.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class AccessTokenDefaultLifetimeTests(unittest.TestCase):
    def test_identity_yaml_default_is_fifteen_minutes(self):
        text = (ROOT / "identity-service/src/main/resources/application.yml").read_text()
        self.assertIn("expiration-seconds: ${AETHERIS_JWT_EXPIRATION_SECONDS:900}", text)

    def test_identity_code_fallback_is_fifteen_minutes(self):
        text = (ROOT / "identity-service/src/main/java/io/aetheris/identity/JwtService.java").read_text()
        self.assertIn('@Value("${aetheris.jwt.expiration-seconds:900}")', text)
        self.assertIn("MAX_ACCESS_TOKEN_LIFETIME_SECONDS = 3600L", text)

    def test_no_deployment_reintroduces_one_hour_tokens(self):
        for path in [*ROOT.glob("docker-compose*.yml"), *ROOT.glob("helm/**/*.yaml")]:
            text = path.read_text()
            self.assertIsNone(re.search(r"AETHERIS_JWT_EXPIRATION_SECONDS:\s*\"?3600", text), path.name)


if __name__ == "__main__":
    unittest.main()
