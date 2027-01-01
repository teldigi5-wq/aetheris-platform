<div align="center">

# Aetheris Platform

<img src="docs/assets/aetheris-banner.svg" alt="Aetheris Platform — open-source foundations for secure, observable distributed systems" width="100%" />

**Open-source foundations for secure, observable distributed systems.**

Java 21 · Spring Boot 4 · React · Event-driven infrastructure

[Quick start](#quick-start) · [Architecture](#architecture) · [Security](#security-highlights) · [Documentation](#documentation) · [Contribute](CONTRIBUTING.md)

[![Build](https://github.com/teldigi5-wq/aetheris-platform/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/teldigi5-wq/aetheris-platform/actions/workflows/build.yml)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![React](https://img.shields.io/badge/React-19_+_TypeScript-61DAFB?logo=react&logoColor=111827)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
![License](https://img.shields.io/badge/License-Apache_2.0-blue)

[![XERJ Corpus Hub contributor](https://hub.xerj.org/contributors/teldigi5-wq/badge.svg)](https://hub.xerj.org/contributors/teldigi5-wq)

</div>

---

## Overview

Aetheris is an actively maintained, open-source portfolio and reference platform for building and studying production-style distributed systems. It treats **security and verification as first-class features**:

- **Four Spring Boot services** behind an API gateway: identity (login, JWT, refresh
  tokens), users, and an audit log fed by asynchronous events.
- **PostgreSQL, Redis and RabbitMQ**, with full metrics, logs and traces through
  OpenTelemetry, Prometheus, Loki, Tempo and Grafana.
- **Defence in depth**: every backend service verifies signed JWTs itself, so bypassing the
  gateway does not bypass authentication.
- **Evidence-driven CI**: real-container end-to-end proofs, image vulnerability gates,
  dependency scanning, reproducible builds and secret scanning on every change.

A separate repository, [`aetheris-ai-runtime`](https://github.com/teldigi5-wq/aetheris-ai-runtime),
holds the AI orchestration runtime that integrates with this platform through a versioned
contract.

## Who is it for?

| Audience | Practical starting point |
|---|---|
| Backend developers | Explore service boundaries, authentication and event-driven auditing. |
| Platform engineers | Examine local orchestration, Helm deployment and observability patterns. |
| Security engineers | Study documented vulnerabilities, regression proofs and supply-chain controls. |
| Students and contributors | Run the local demo and investigate a focused engineering problem. |

Aetheris is a reference implementation, not a managed service or a production-ready distribution. See [project status](#project-status) for limitations.

## Architecture

```mermaid
flowchart LR
    Browser["Dashboard<br/>React + TypeScript"] --> GW["API Gateway<br/>Spring Cloud Gateway"]
    GW --> ID["Identity Service<br/>login · JWT · refresh tokens"]
    GW --> US["User Service"]
    GW --> AU["Audit Service"]
    GW --> RT["AI Runtime<br/>(external repository)"]
    ID --> PG[(PostgreSQL)]
    US --> PG
    AU --> PG
    GW --> RD[(Redis<br/>rate limits · logout cutoffs)]
    US -- "user.created / user.deleted" --> MQ{{RabbitMQ}}
    MQ --> AU
    subgraph Observability
      OT[OpenTelemetry] --> PR[Prometheus] & LK[Loki] & TP[Tempo] --> GF[Grafana]
    end
```

| Service | Responsibility | Port (loopback) |
|---|---|---|
| Dashboard | React UI | 3000 |
| API Gateway | Routing, JWT verification, scopes, rate limits | 8080 |
| User Service | User management, publishes domain events | 8081 |
| Identity Service | Registration, login, access/refresh tokens | 8082 |
| Audit Service | Consumes events into an append-only audit log | 8083 |

All host ports bind to `127.0.0.1` only. Datastores publish no host ports.

## Quick start

**Requirements:** Git, Docker with Compose v2, Python 3.

```bash
git clone https://github.com/teldigi5-wq/aetheris-platform.git
cd aetheris-platform

# Create .env with five unique random secrets (refuses to overwrite an existing .env)
python3 -c "import re,secrets;t=open('.env.example').read();t=re.sub(r'(?m)^(AETHERIS_[A-Z_]+=)$',lambda m:m.group(1)+secrets.token_hex(32),t);open('.env','x').write(t)"

# Local demo only: allow creating an account through the UI/API
echo "AETHERIS_SELF_REGISTRATION_ENABLED=true" >> .env

docker compose up --build
```

Then open <http://localhost:3000>. With observability:
`docker compose --profile observability up --build` (Grafana on <http://localhost:3001>).

The services refuse to start with missing, weak or known placeholder secrets. That is
intentional. See the [demo guide](docs/demo-guide.md) for a guided walkthrough.

## Security highlights

- **JWT everywhere:** the gateway *and* each backend verify signature, issuer, audience,
  expiry and role/scope. RS256 key pinning with bounded key-rotation overlap is supported.
- **Instant logout on every port:** logging out writes a cutoff that the Gateway, User,
  Audit and the AI runtime each enforce themselves, so a revoked token fails on a
  service's own port too (see case study 9).
- **Organizations and roles:** tokens carry the active organization and the account's
  role (OWNER, ADMIN or MEMBER); the AI runtime checks the claim itself and never trusts
  a header.
- **Opt-in internal mTLS (in progress):** Identity, User and Audit can require the
  Gateway's SPIFFE workload certificate, and the Gateway can present it, each proven with
  real processes in CI. Off by default; see the
  [mTLS plan](docs/security/INTERNAL_MTLS_PLAN_20261228.md) for what is and is not done.
- **Fail-closed configuration:** placeholder and weak secrets are rejected at startup.
  Helm refuses to render weak or reused credentials.
- **Supply chain:** digest-pinned base images, Trivy image gates, CycloneDX SBOMs scanned
  with OSV (588 Java components, 0 known vulnerabilities at last scan), CodeQL,
  OpenSSF Scorecard and reproducible builds.
- **Found and fixed, with proof first:** four real security and reliability bugs, each
  reproduced by a failing CI test before the fix. See
  **[security case studies](docs/security/case-studies.md)**.

Report vulnerabilities as described in [SECURITY.md](SECURITY.md).

## Testing and CI

- Java unit and integration tests in every service, including real-HTTP tests on an
  embedded Tomcat.
- Python policy tests (`tests/`) that guard security invariants such as pinned images,
  fail-closed workflows and Helm safety gates.
- Full-stack proofs that boot the real containers and check authentication, events,
  restarts, startup order and data recovery.
- `main` is protected. Changes land through pull requests with green CI.

## Engineering challenges and how we solved them

Every fix below was **reproduced by a failing CI test before it was fixed**. Full write-ups are in [security case studies](docs/security/case-studies.md).

| # | Challenge | How we solved it |
|---|---|---|
| 1 | **Cross-user data access through a trusted header (IDOR).** The orchestrator trusted a caller-supplied owner header. | The gateway now binds the memory owner to the **verified JWT `uid`** and ignores client-supplied identity headers. |
| 2 | **Authentication bypass with an encoded URL.** Encoded and matrix-parameter `/api` paths slipped past the User and Audit JWT filters. | The filters **fail closed on any non-plain path**, and real-HTTP tests on embedded Tomcat prove the bypass is gone. |
| 3 | **Audit crashed depending on container start order.** Shared-schema migrations raced on a fresh install. | Audit **owns its own PostgreSQL schema**, so startup order can no longer block it. A `service-startup-order-proof` workflow keeps it that way. |
| 4 | **One malformed message could stall the audit log.** A poison RabbitMQ event was requeued forever. | Poison and conflicting events are **rejected without requeue**, so the consumer keeps draining the queue. |
| 5 | **A stolen refresh token kept working after the victim noticed.** | Reuse of a rotated refresh token now **revokes every session on the account**. |
| 6 | **Parallel 401s in the dashboard raced to rotate the refresh token,** logging users out. | The dashboard uses **single-flight refresh**: concurrent 401s share one rotation. |
| 7 | **Weak or default secrets in deployments.** | Services refuse to start on placeholder or weak secrets, and Helm **refuses to render** weak, reused or default JWT and datastore credentials. |
| 8 | **Image CVEs and flaky dependency downloads in CI.** Maven Central rate-limited shared runners with HTTP 429, and base-image packages picked up new CVEs. | Builds use a GCS Maven mirror with strict checksums and Central as fallback. The dashboard image applies all Alpine security updates at build time and drops unused nginx XML modules instead of pinning packages. |
| 9 | **Keeping claims honest across 30+ stages of work.** | An evidence-integrity test suite fails CI if the README or roadmap overstates what has been verified, for example by claiming physical-hardware validation. |

## Branches and development workflow

| Branch or prefix | Purpose |
|---|---|
| `main` | Protected. Promoted only from the canonical branch with green CI. |
| `feature/syntra-aetheris-foundation-v2` | Canonical integration branch. Reviewed PRs land here first. |
| `security/*`, `fix/*`, `hardening/*` | Focused fixes, each starting with a failing proof test |
| `test/*`, `integration/*` | Runtime proofs: JWT rotation, revocation, Flyway, mTLS, disaster recovery |
| `release/*` | Release-candidate reconciliation |
| `docs/*`, `ci/*`, `chore/*` | Documentation, workflow and maintenance changes |

More than 100 GitHub Actions workflows act as executable evidence, including CodeQL, OSV over CycloneDX SBOMs, Trivy, OpenSSF Scorecard, Helm security rendering, data-recovery and observability proofs.

## Repository map

```text
gateway/ identity-service/ user-service/ audit-service/   Spring Boot services
dashboard/                                               React + TypeScript UI
apps/syntra-desktop/                                     Tauri desktop client (Rust + JS)
deploy/helm/                                             Kubernetes Helm chart
observability/                                           OTel, Prometheus, Loki, Tempo, Grafana
contracts/ architecture/                                 Cross-repository contracts
tests/ tools/                                            Policy tests and runtime proofs
docs/                                                    Architecture, guides, security notes
```

## Documentation

- [Architecture](docs/architecture.md) · [Architecture decisions](docs/architecture-decisions.md)
- [Security case studies](docs/security/case-studies.md) · [Token flow and threat model](docs/security/token-flow.md) · [Internal mTLS plan](docs/security/INTERNAL_MTLS_PLAN_20261228.md)
- [Demo guide](docs/demo-guide.md) · [Kubernetes](docs/kubernetes.md) · [Observability](docs/observability.md)
- [Interview guide](docs/interview-guide.md)
- Project history: [master roadmap](docs/master-roadmap.md) · [master build spec](docs/master-build-spec.md) · [October 2026 status ledger](docs/history/README-2026-10-25.md)

## Project status

Active portfolio project. It is **not deployed to production**, and production use would
require an operator security review.

- **Development flow:** work lands on `feature/syntra-aetheris-foundation-v2` through
  reviewed PRs, then is promoted to the protected `main` branch with green CI.
- **Roadmap:** the original repository roadmap reached **Stage 34 / 34**, and that
  history is kept as-is. There is no Stage 35: later work is tracked as normal releases
  in the [current release roadmap](docs/current-release-roadmap-20261025.md). The
  Stage 26 evidence-integrity guard keeps this README from overstating what has been
  verified.
- **AI runtime access is organization- and role-scoped, with known limits:** the certified
  runtime (`d1a10787`) verifies the Identity token itself. Inside an organization every
  member can see its AI tasks, and only the creator or an OWNER/ADMIN can change them; other organizations and historic ownerless tasks get 404, and a logged-out
  token is refused by the runtime too. Projects are a narrowing label on tasks: the
  runtime filters by the project id but does not check that the project exists. The
  logout cutoff lives in Redis, which is not durable, and the active organization is
  stored per account, so switching it affects every device.
- **AI runtime on real hardware:** status `BLOCKED_PENDING_HARDWARE`.
  Physical-PC validation remains pending. CI evidence is not a substitute for testing on
  the target workstation.

## Roadmap

**Delivered**
- [x] Four Spring Boot services, the API gateway, and the React dashboard and Tauri desktop client
- [x] JWT verification in every service, RS256 key pinning and rotation, refresh-token reuse detection
- [x] Full observability stack (OTel → Prometheus, Loki, Tempo → Grafana)
- [x] Helm chart with fail-closed credential policy, SBOM and OSV supply-chain gates
- [x] Versioned contract with [`aetheris-ai-runtime`](https://github.com/teldigi5-wq/aetheris-ai-runtime), with per-user tasks and missions
- [x] Versioned Flyway migrations for Identity, User and Audit, with fail-closed schema validation
- [x] 15-minute access tokens with transparent single-flight refresh in the dashboard
- [x] Instant logout: a revoked session is refused at the Gateway, User, Audit and the AI runtime
- [x] Organizations with roles, organization-scoped AI tasks and project labels, with a dashboard switcher and project filter
- [x] Opt-in workload mTLS for Identity, the Gateway, User and Audit (internal mTLS plan, stages A to C)
- [x] Opt-in TLS with certificate verification from the services to PostgreSQL and Redis (internal mTLS plan, stage D, RabbitMQ excluded)

**Next**
- [ ] Audit Flyway default-deny baseline, with a safe migration path for existing installs
- [ ] Physical-PC validation of the AI runtime (currently `BLOCKED_PENDING_HARDWARE`)

**Later**
- [ ] Internal mTLS between services: RabbitMQ TLS, certificate rotation and the AI runtime edge are still open (stages D to F)
- [ ] Production deployment after an operator security review

## Get involved

Start with the [demo guide](docs/demo-guide.md), then explore the [open issues](https://github.com/teldigi5-wq/aetheris-platform/issues). Documentation corrections, reproducible bug reports and focused tests are useful contributions.

- [Contribution guidelines](CONTRIBUTING.md)
- [Support and troubleshooting](SUPPORT.md)
- [Security reporting](SECURITY.md)
- [Code of conduct](CODE_OF_CONDUCT.md)
- [Changelog](CHANGELOG.md)

## License

[Apache License 2.0](LICENSE) © Poojana Kaveesh Sellahewa
