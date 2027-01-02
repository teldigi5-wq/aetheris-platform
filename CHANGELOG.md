# Changelog

All notable repository-level changes to Aetheris are documented here. This changelog describes source and engineering-state changes; it does not convert repository evidence into physical-PC validation.

## Unreleased

### December 2026 summary (development review, all merged to protected `main`)

- **Sessions and logout:** 15-minute access tokens with single-flight refresh in the dashboard; instant logout through a Redis cutoff enforced at the Gateway, User, Audit and the AI runtime (each on its own port); refresh-token reuse revokes every session on the account.
- **Organizations:** Identity owns organizations and members; tokens carry the active organization and role (OWNER, ADMIN, MEMBER); the AI runtime scopes tasks by the verified organization, with project ids as a narrowing label; the dashboard gains an organization switcher and a project filter.
- **Dependency security:** JJWT CVE-2026-142242 mitigation (compact-JWS shape check and refusal of compressed tokens) in the platform services and the AI runtime; Tomcat 11.0.29; the certified AI-runtime revision is `d1a10787`.
- **Governance:** the canonical branch now has its own ruleset with the same required checks as `main` (minus the canonical-line check); a promotion PR to `main` still has to come from the canonical branch.
- **Internal mTLS, opt-in stages A to C:** Identity, User and Audit can require the Gateway's SPIFFE workload certificate, and the Gateway can present it (`identity-mtls` and `user-audit-mtls` profiles); each stage is proven by real-process CI jobs with a per-run synthetic CA. Everything is off by default. Datastore TLS, certificate rotation and the AI runtime edge are not done, and nothing is deployed with these profiles. See `docs/security/INTERNAL_MTLS_PLAN_20261228.md`.
- **Datastore TLS, opt-in (stage D, PostgreSQL and Redis only):** the `datastore-tls` profile makes Redis use TLS against a pinned CA, and Identity, User and Audit refuse to start unless PostgreSQL uses `sslmode=verify-full` with a root certificate; proven with the real services against a TLS PostgreSQL and a TLS-only Redis. RabbitMQ TLS is not done.
- **Documentation and hygiene:** flagship README, CONTRIBUTING and SUPPORT refresh; compiled Python bytecode is no longer tracked.

### Java container eMudhra trust maintenance — development review (9 November 2026)

- Isolate patched official Temurin 21.0.13+9 base-image digests for the four Java service JDK/JRE stages without merging unrelated, conflicting PR #309 changes.
- Add actual container-version/truststore and positive/negative Java HTTPS verification; retain Maven checksum, non-root service and historical source-ownership contracts.
- Leave existing Java 21.0.12 host/CI version pins and deployed operator image inventory for a separately reviewed update. This source candidate is not production deployment or certification.

### Gateway recovery repeatability (9 November 2026, development review)

- Preserve the original 17-check hosted release-proof contract and 180-second health wait, while requiring two complete fail-closed gateway stop/restart cycles with exact-image and protected-user-state checks.
- Save allowlisted Docker status/exit/health evidence after controlled stops and restart attempts; exclude environment variables, raw health logs and credentials.
- Add isolated snapshot-redaction unit tests, exact-head workflow assertions and issue #312 operator gates. No Compose, gateway application, infrastructure deployment or physical-PC evidence changed.
- Reconcile README/master roadmap/release-readiness source status: Node, NGINX and fixed Alpine zlib have already been merged to protected main by PRs #407/#409, but were not production-deployed by those promotions.

### Dashboard NGINX security maintenance — development review candidate (8 November 2026)

- Propose an isolated final-runtime bump from NGINX 1.31.5 to official NGINX 1.31.8 Alpine 3.24 with an immutable image index digest; retain the already-merged Node 22.23.4 builder and all proxy/application config unchanged.
- Pin Alpine runtime `zlib=1.4-r0` to remediate CVE-2026-4738, and verify that version inside the running container.
- Add a final-stage pin regression test and an actual Docker/NGINX runtime smoke step to the existing dashboard CI job, including SPA fallback and response-header assertions; capture all-severity Trivy evidence with a fail-closed High/Critical gate.
- Source candidate only: no protected-main promotion, production deployment, live upstream gateway/HTTPS validation or physical-PC certification is implied.

### AI-runtime extraction and release alignment

- Completed the source-ownership split between `teldigi5-wq/aetheris-platform` and `teldigi5-wq/aetheris-ai-runtime`; runtime-owned roots are no longer duplicated in the platform repository.
- Platform-owned verification now includes core-source independence, external-runtime readiness/evidence, and an exact certified-runtime reference instead of rebuilding extracted runtime source locally.
- The platform-recorded certified AI-runtime checkpoint remains `68af39a1115a7330020c18b6e2cb601e66b8f22f`; newer runtime `main` commits do not become certified automatically.
- Aligned README, architecture, reviewer, interview, demo, contribution, security, verification and release-readiness documentation with the split-repository model.
- Aligned the `v0.1.0-pre-pc` candidate narrative so platform validation and runtime-owned certification are reported separately.
- Identified administrative required-status drift in the active `Protect stable main` GitHub ruleset after extraction: legacy platform-local runtime contexts must be replaced with the current platform check names before release publication.
- Preserved `BLOCKED_PENDING_HARDWARE`, no production-activation claim, no registry-publication claim, no live-money execution claim, and the distinction between hosted CI evidence and physical-PC validation.
- No `v0.1.0-pre-pc` GitHub release or immutable platform release tag has been published yet.

### Evidence-first portfolio proof

- Added a machine-readable core-platform evidence manifest at `build-evidence/portfolio/core-platform-evidence.json`.
- Added `tools/validate_portfolio_evidence.py`, which fails closed when a claimed core-platform evidence path or required marker disappears.
- Added regression tests for missing evidence, missing markers and truth-boundary drift.
- Added the dedicated `Portfolio Evidence` CI workflow, including two-pass deterministic report comparison and an uploaded evidence artifact.
- Added `docs/portfolio-evidence.md` with claim-to-source mappings, reviewer commands and explicit limits on what repository evidence proves.
- Added `docs/portfolio-case-study.md` as a recruiter/interview case study centered on defensible platform-engineering decisions and trade-offs.
- Linked the evidence pack and case study from `docs/portfolio-scope.md` so the current README reviewer path leads to verifiable proof rather than feature-count claims.
- Runtime proof remains separate: no screenshots, external adoption, production-readiness or physical-machine success is claimed by this repository validator.

### Portfolio credibility consolidation

- Reframed the root README so the primary portfolio story is the cloud-native platform foundation: gateway, identity, PostgreSQL, Redis, RabbitMQ, observability, resilience, Docker, Kubernetes and Helm.
- Added `docs/portfolio-scope.md` with explicit maturity labels separating core platform engineering from later Syntra/Aetheris research and pre-PC integrations.
- Reworked the interview and demo guides to lead with defensible distributed-systems/platform engineering and discuss AI/operator extensions only as a secondary track.
- Retained the later **Stage 34 / 34** roadmap statement for historical/validation-contract continuity while explicitly preventing it from becoming the headline portfolio claim.
- Preserved published development history rather than rewriting it for appearance; stale temporary branches remain scheduled for final project cleanup.

### Release preparation

- Prepared the first formal repository pre-PC release candidate: `v0.1.0-pre-pc`.
- Added semantic versioning and release-class rules that reserve `v1.0.0` for a later, explicitly validated milestone.
- Added GitHub generated-release-note categorization through `.github/release.yml`.
- Added dedicated release-candidate notes in `docs/releases/v0.1.0-pre-pc.md`.
- No GitHub release or immutable tag has been published yet.

### Added

The entries below record historical repository work completed before the AI-runtime extraction. Runtime-owned implementations described here now live in `teldigi5-wq/aetheris-ai-runtime`; these changelog entries are retained as project history rather than as claims of current platform source ownership.

- Aetheris Operator v2 site-skill catalog and deterministic autonomous-web-task compiler with per-skill physical-validation gates.
- Starter LinkedIn profile-inspection/About-update and Vercel deployment-inspection/trigger templates, each constrained to its declared domain and evidence contract.
- Bounded read-only recovery with a maximum of two attempts, while external mutation skills receive no blind automatic retry.
- Ephemeral required-value references for mutation inputs, per-skill validation allowlisting, and regression tests that keep unvalidated production-site selectors fail-closed.
- Aetheris Operator v1 generic browser control plane with domain allowlists, deterministic action/effect classification, owner-policy evaluation, approval gates, emergency-stop enforcement and evidence requirements.
- A loopback-only W3C WebDriver adapter for future Chrome/Edge browser execution on the owner PC, with redirect containment after every action and no remote WebDriver control path.
- Generic browser actions for navigation, click, typed input through ephemeral value references, upload through file references, screenshots, bounded extraction and waits; downloads fail closed until file evidence exists.
- Browser regression tests covering runtime truth, domain containment, non-HTTP rejection, `PRIVATE` protected-data blocking, approval-gated mutations, financial hard-blocks and disabled-runtime execution.
- Aetheris Reach Layer v1 with a 15-channel external-information catalog, preferred/fallback backend modeling, governed routing, runtime doctor reporting, non-mutating install planning, and explicit implementation-state truth.
- Reach policy integration so runtime routes remain subject to owner rules, `ZERO_COST`, `PRIVATE`, credential readiness, and physical-validation boundaries.
- Reach regression tests that prevent planned social/web adapters from being reported as working capabilities before their execution adapters exist.
- Public Excellence documentation and reviewer orientation.
- Current Syntra × Aetheris architecture and interview guide.
- Reproducible demo guide.
- Community support and conduct documentation.
- Release-readiness checklist for a future repository release.

### Changed

- Repository documentation now reflects the completed **Stage 34 / 34** roadmap without making stage count the primary recruiter narrative.
- Contribution guidance follows the canonical development branch `feature/syntra-aetheris-foundation-v2` and protected `main` promotion flow, with reviewed `release/*` branches permitted by Stage 27 for stable promotion.
- Dependabot routine version-update PRs are disabled while security/vulnerability updates remain available.

### Safety and truth boundaries

- Physical-machine status remains `BLOCKED_PENDING_HARDWARE`.
- Physical-PC validation remains pending.
- Operator/site-skill and browser work is runtime-owned after extraction and remains subject to its exact physical-validation gates.
- Generic browser repository support does not assert that Chrome/Edge, WebDriver, authenticated sessions or site-specific workflows are validated on the owner PC.
- Hosted CI is repository evidence, not physical-PC validation.
- `ALLOW` means eligible to execute, not proof that execution occurred.
- Success requires verification evidence or an explicit `UNVERIFIED` result.
- Emergency precedence remains `STOP > TAKE_CONTROL > PAUSE > NORMAL`.
- Live-money execution, withdrawals, and transfers remain outside the default trusted AI path.

## Repository roadmap completion

The later Syntra × Aetheris repository roadmap reached **Stage 34 / 34** before the first formal GitHub release. This represents repository-side architecture, governance, validation and evidence work. It does not assert validation of the eventual owner PC, local-model performance, GPU acceleration, thermals, voice hardware or unrestricted host execution.

## Release policy

Future release entries should identify:

- the exact platform tag and commit;
- the exact certified AI-runtime checkpoint when runtime integration is part of the release;
- whether the release is repository-only, pre-PC, or physically validated;
- the platform and runtime validation gates that passed for their respective ownership scopes;
- known limitations and deferred physical checks;
- any compatibility, security, governance, or migration impact.

A release must never imply physical validation unless physical evidence exists.
