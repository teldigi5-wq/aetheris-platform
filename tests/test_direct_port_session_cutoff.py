"""Instant logout on the direct ports: exact-source safety gate.

Follows #487 (Gateway SessionCutoffFilter). The Gateway is not the only way to
reach User and Audit, so their own filters must honor the same Redis cutoff.
This does NOT enable the B62-G5 test-only seam; it is a separate production
hook. See docs/operations/instant-logout.md.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SERVICES = {
    "user-service": "io/aetheris/users/security",
    "audit-service": "io/aetheris/audit/security",
}
KEY_PREFIX = "aetheris:auth:not-before:"


def main(service):
    return ROOT / service / "src/main/java" / SERVICES[service]


class DirectPortSessionCutoff(unittest.TestCase):
    def test_filter_requires_a_lookup_and_fails_closed(self):
        for service in SERVICES:
            src = (main(service) / "DirectApiJwtFilter.java").read_text()
            self.assertIn("SessionCutoffLookup", src, service)
            self.assertIn('Objects.requireNonNull(cutoffs, "cutoffs")', src, service)
            self.assertIn("SC_SERVICE_UNAVAILABLE", src, service)
            self.assertIn("Session revoked", src, service)
            self.assertNotIn("@Bean", src, service)
            # No switch that could turn revocation off in a deployment.
            for forbidden in ("session-cutoff.enabled", "revocation-enabled", "aetheris.session"):
                self.assertNotIn(forbidden, src, service)
            # Decided right after the token is verified, before role/scope checks.
            self.assertLess(src.index("cutoffs.notBefore("), src.index("boolean authorizedScope ="), service)

    def test_the_g5_test_only_seam_is_untouched(self):
        for service in SERVICES:
            src = (main(service) / "DirectApiJwtFilter.java").read_text()
            self.assertIn("this.b62g5TestOnlyDecision = injectedDecision;", src, service)
            self.assertIn("previousKid, previousNotAfter, clock, null);", src, service)

    def test_redis_lookup_shares_identitys_key_and_never_caches(self):
        identity = (ROOT / "identity-service/src/main/java/io/aetheris/identity/RedisSessionCutoffs.java").read_text()
        self.assertIn(f'"{KEY_PREFIX}"', identity)
        for service in SERVICES:
            src = (main(service) / "RedisSessionCutoffLookup.java").read_text()
            self.assertIn(f'"{KEY_PREFIX}"', src, service)
            self.assertIn("StringRedisTemplate", src, service)
            for cache in ("@Cacheable", "ConcurrentHashMap", "Caffeine", "Map<"):
                self.assertNotIn(cache, src, service)
            # A malformed stored value must raise (denied), never be treated as "no cutoff".
            self.assertIn("Long.parseLong", src, service)

    def test_redis_is_configured_with_a_short_command_timeout(self):
        for service in SERVICES:
            yml = (ROOT / service / "src/main/resources/application.yml").read_text()
            match = re.search(r"timeout: (?:\$\{[A-Z_]+:)?(\d+)ms", yml)
            self.assertIsNotNone(match, service)
            self.assertLessEqual(int(match.group(1)), 1000, service)

    def test_audit_service_can_reach_redis(self):
        pom = (ROOT / "audit-service/pom.xml").read_text()
        self.assertIn("spring-boot-starter-data-redis", pom)
        compose = (ROOT / "docker-compose.core.yml").read_text()
        audit = compose.split("  audit-service:")[1]
        audit = re.split(r"\n  [a-z][a-z0-9-]*:\n", audit)[0]
        for needle in ("SPRING_DATA_REDIS_HOST: redis", "SPRING_DATA_REDIS_PORT: 6379",
                       "SPRING_DATA_REDIS_PASSWORD:", "redis:\n        condition: service_healthy"):
            self.assertIn(needle, audit)

    def test_operations_doc_covers_direct_ports(self):
        doc = (ROOT / "docs/operations/instant-logout.md").read_text()
        for phrase in ("direct port", "User", "Audit", "fail closed", "503"):
            self.assertIn(phrase, doc)


if __name__ == "__main__":
    unittest.main()
