# Security case studies

Eight real problems found in this platform in November and December 2026. Each was handled the same way:

1. Reproduce it with a test that **fails** on the unfixed code.
2. Fix it.
3. Keep the test as a permanent regression guard.

The links point to the pull requests with the CI evidence.

---

## 1. Cross-user data access through a trusted header (IDOR)

**PR:** [#445](https://github.com/teldigi5-wq/aetheris-platform/pull/445) · **Severity:** high (authenticated users)

**What was wrong.** The AI runtime's memory API decides whose records a request may read
or change from the `X-Aetheris-Owner-Id` header. The gateway removed the other identity
headers (`X-Aetheris-User-Id`, role, scopes) from incoming requests, but not this one. Any
logged-in user with orchestrator access could set the header to another user's ID and
read, edit or delete that user's memory records.

**How it was found.** Reviewing an old, unmerged PR that touched the same area, then
tracing the header from the runtime controller back through the gateway.

**Fix.** The gateway treats the header as an identity header:
- it is stripped from every request, including public routes
- on memory routes it is set only from the verified JWT user ID
- a token without a numeric user ID is rejected with 401

**Proof.** Three gateway tests (23 → 26) cover a spoofed owner being replaced, the header
never reaching other routes, and rejection without a user ID. A static guard test stops
the header from being dropped again.

**Lesson.** Any header a downstream service *trusts* is an authorization input. The edge
must strip it from clients and derive it from verified identity, and so must every
service the header passes through.

---

## 2. Authentication bypass with an encoded URL

**PR:** [#449](https://github.com/teldigi5-wq/aetheris-platform/pull/449) · **Severity:** high (service ports)

**What was wrong.** The User and Audit services each verify JWTs themselves, as a second
layer behind the gateway. To decide which requests needed that check, the filter looked at
the **raw** request path for an `/api` prefix. The servlet container and Spring MVC
normalise paths before choosing a controller: they decode `%61` to `a` and strip
`;matrix` parameters. So the filter and the controller disagreed about the path.

**Proof (test written before the fix).** On the unfixed code, a request with **no token**
to `GET /%61pi/users` returned **HTTP 200 with the user list**.

**Fix.** The filter now fails closed. It skips authentication only for *plain* paths:
- no `%`, `;`, `//`, `\` or dot segments
- not the API root in any representation (raw URI, servlet path, path info),
  compared case-insensitively

Everything else requires a valid token. This matches the gateway's model, which was not
affected because it rejects ambiguous paths outright.

**Proof after the fix.** A real-HTTP test against an embedded Tomcat covers eight path
spellings, including `/%61pi/`, `/api;v=1/`, `;jsessionid` and `//api/`. All are denied,
and the business service is never called.

**Lesson.** When a security check and request routing parse the same input differently,
attackers live in the gap. Decide on the *normalised* form, or fail closed on anything
that isn't plainly safe.

---

## 3. Audit service crash depending on container start order

**PRs:** [#452](https://github.com/teldigi5-wq/aetheris-platform/pull/452), [#454](https://github.com/teldigi5-wq/aetheris-platform/pull/454) · **Severity:** availability

**What was wrong.** All services share one PostgreSQL database. Audit manages its schema
with Flyway with `baseline-on-migrate: false`, a safety setting that refuses to touch a
non-empty schema with no Flyway history. Identity and User create their tables in the
same `public` schema at startup. If their containers started first, Audit crashed on boot,
and on every restart after that:

```
FlywayException: Found non-empty schema(s) "public" but no schema history table.
```

The normal end-to-end CI usually passed only because Audit usually won the race.

**Proof (test written before the fix).** A new CI workflow forces the bad order on a fresh
database (Identity and User first, then Audit) and requires all three to be healthy and
to survive a restart. On the unfixed code Audit crashed with the error above.

**Fix.** Audit owns its own `audit` schema. Its Flyway safety check now looks only there,
and its database connections default to it. The safety setting stays strict, and the
existing migration file is untouched, so its checksum is unchanged.

**Lesson.** "Works in CI" can be a race you keep winning. Force the worst ordering on
purpose. Also prefer one schema per service: shared schemas couple services in ways
nobody sees until startup.

---

## 4. One malformed message could stall the audit log

**PR:** [#460](https://github.com/teldigi5-wq/aetheris-platform/pull/460) · **Severity:** availability and integrity

**What was wrong.** Audit consumes User events from RabbitMQ.
- **Poison messages:** a malformed message (bad timestamp, missing user ID) threw a parse
  exception, which Spring AMQP treats as retryable by default. The broker redelivered the
  same message forever, and events behind it stopped being recorded.
- **Bad data:** missing fields were stored as the literal text `"null"`.
- **Silent drops:** `INSERT … ON CONFLICT DO NOTHING` silently dropped a *different*
  event that reused an existing event ID.

**Proof (test written before the fix).** On the unfixed code, CI failed with
`DateTimeParseException` instead of a no-requeue rejection.

**Fix.**
- Strict parsing of every field. Anything malformed is rejected **without requeue** and
  logged by event ID only, with no personal data.
- For a duplicate event ID, an identical replay (normal after a network hiccup) is
  accepted. Different content is rejected and logged as a conflict.
- No dead-letter queue was added, deliberately. Changing an existing durable queue's
  arguments makes RabbitMQ reject the redeclaration on existing installs, so that needs
  its own migration plan.

**Proof after the fix.** The unit tests pass, and full-stack CI still records real
User → RabbitMQ → Audit events, so valid traffic is unaffected.

**Lesson.** At-least-once delivery needs three things: classify errors as retryable or
not, keep handlers idempotent, and detect conflicts rather than silently dropping data.

---

## 5. A stolen refresh token kept working after the victim noticed

**PR:** [#468](https://github.com/teldigi5-wq/aetheris-platform/pull/468) · **Severity:** high (session hijack persistence)

**What was wrong.** Refresh tokens rotate: each use revokes the old token and issues a new
one. But when a revoked, unexpired token was presented again, Identity only rejected it.
If an attacker stole a token and used it first, the attacker held a valid 7-day session
and the victim was simply told "invalid".

**Proof (test written before the fix).** A real PostgreSQL 16 test rotates a token as the
"attacker", replays it as the "victim", and checks the attacker's session. On the unfixed
code CI failed: *"Reuse must revoke the session minted from the leaked token"*.

**Fix.** RFC 9700 §4.14.2 reuse detection:
- Reuse of a revoked token revokes **every active refresh session of the account**, then
  rejects the request. That's stricter than per-family revocation, and it needs no schema
  migration (identity migrations are owner-gated).
- The revocation runs in its own `REQUIRES_NEW` transaction. The runtime exchange rolls
  back on every exception, and the rejection *is* an exception, so a revocation in the
  same transaction would have been silently undone. The PostgreSQL test proves it commits.
- Expired and unknown tokens don't trigger it. Other accounts are untouched.

**Proof after the fix.** Unit and PostgreSQL tests pass. The Docker end-to-end proof adds
`security.reuse-revokes-account-sessions` and still shows exactly one winner out of 8
concurrent refreshes.

**Trade-off.** A client that refreshes twice at once with the same token can be signed
out. Access JWTs already issued stay valid until they expire (≤ 1 hour).

**Lesson.** Rejecting a bad request isn't always enough: some failures are evidence of
an attack and need a response. And check what the *caller's* transaction does with
your writes when you throw.

---

## 6. The dashboard signed users out about once an hour

**PR:** [#471](https://github.com/teldigi5-wq/aetheris-platform/pull/471) · **Severity:** high (availability; amplified by #468)

**What was wrong.** The dashboard loads about 20 endpoints in parallel. When the 1-hour
access token expired, every request got 401 and rotated the **same** refresh token on its
own. One rotation won; every loser signed the user out. After case study 5's fix, each
extra rotation also looked like token theft and revoked **all** the account's sessions.

**Proof (failing first).** A small `singleFlightRotation` module was tested with Node's
built-in runner (no new dependencies). In the first commit it passed calls straight through,
which is today's behaviour, and 4 of 5 tests failed on CI. Example: 21 parallel 401s caused
21 rotations instead of 1.

**Fix.** One rotation per refresh token, shared by every waiting request. A request that
started before the rotation and failed after it reuses that rotation's result instead of
presenting the old token again. A rejected rotation (signed out) is shared; a network
error may be retried.

**Lesson.** A security fix can turn an existing client bug into an outage. When you tighten
a protocol, check every client that speaks it.

---

## 7. Any user could see every user's AI tasks

**PRs:** runtime [#309](https://github.com/teldigi5-wq/aetheris-ai-runtime/pull/309),
platform [#473](https://github.com/teldigi5-wq/aetheris-platform/pull/473) and
[#475](https://github.com/teldigi5-wq/aetheris-platform/pull/475) · **Severity:** high (cross-user data exposure)

**What was wrong.** AI runtime tasks and missions had no owner. Any account with orchestrator
access could list and read everyone's tasks, history and live events. A newer runtime closed
the leak by returning 404 for these APIs to **everyone**, which also made the dashboard's
Tasks and Missions panels useless.

**Approach.** Two owner decisions. First, adopt the quarantine (close the leak now, lose the
feature). Second, build a *practical* version of ownership instead of the full multi-week
design, and document its gaps.

**Proof (failing first).** A runtime test signs real tokens for two accounts, Alice and Bob.
On the quarantined code 4 of 5 tests failed (Alice got 404 on her own task). The platform's
integration proofs then repeat it against the real containers: through the gateway **and**
the runtime's direct port, with forged headers.

**Fix.**
- The runtime verifies the Identity JWT **itself**, using the same issuer, audience, claims
  and key policy as the platform services. Identity headers are never trusted.
- Tasks and missions store the owner's `uid` once at creation. It can never be updated.
- Every read, write, history, per-task stream and mission operation is scoped to that owner.
- Historic ownerless tasks stay invisible.
- Every denial is the same no-store 404, so "missing" and "someone else's" look identical.

**Known gaps (documented).** No tenants or projects. A revoked session keeps runtime access
until its access token expires (≤ 1 h).
*Update: both gaps were closed later. Logout is enforced on the runtime's own port (case
study 9) and organizations, roles and project labels now exist (design note below).*

**Lesson.** "Secure by turning it off" is a valid first step, but it isn't a fix. Define the
removal criteria up front: the quarantine's own Javadoc listed exactly what this change proves.

---

## 8. Moving a live schema from Hibernate to Flyway without a manual step

**PR:** [#477](https://github.com/teldigi5-wq/aetheris-platform/pull/477) · **Severity:** medium (operability)

**What was wrong.** Identity and User let Hibernate create and alter their tables at startup
(`ddl-auto: update`). Schema changes were unversioned and unreviewable, and a bad entity
change could silently alter production data.

**The tricky part.** Both services share the `public` schema and start at the same time.
Flyway's safe default, "refuse a non-empty schema with no history", would block whichever
service started second, **even on a fresh install**. Existing databases also already had the
tables.

**Fix.** Each service has its own history table, and uses `baseline-on-migrate` at version 0
with an idempotent V1 (`CREATE … IF NOT EXISTS`, copied from a candidate whose catalog CI
had already proven equal to Hibernate's). Hibernate switches to `validate`, so any drift stops
startup. The owner-approval gates were narrowed, not removed: they now allow exactly this one
file, pinned by hash.

**Proof.** A PostgreSQL 16 workflow runs the real images in three scenarios:
- a fresh database with both services starting at once;
- an existing Hibernate database with live rows, which is adopted with the data intact;
- a dropped column, where Identity refuses to start
  (`Schema validation: missing column [role]`).

**Lesson.** Migration tooling defaults assume one service per schema. Test the concurrent
start and the existing-data path, not just the empty database.

---

## 9. A logged-out token still worked on the services' own ports

**PRs:** [#487](https://github.com/teldigi5-wq/aetheris-platform/pull/487) (instant logout),
[#495](https://github.com/teldigi5-wq/aetheris-platform/pull/495) (User and Audit),
runtime [#313](https://github.com/teldigi5-wq/aetheris-ai-runtime/pull/313) (AI runtime),
[#498](https://github.com/teldigi5-wq/aetheris-platform/pull/498) (certification) ·
**Severity:** medium (revocation bypass for anyone who can reach a service port)

**What was wrong.** Access tokens last up to an hour, so logging out did not end a session.
#487 fixed that: Identity writes a "not before" time to Redis on logout and on refresh-token
reuse, and the Gateway rejects any token issued earlier. But the Gateway is only one way in.
User (8081), Audit (8083) and the AI runtime (8090) verify the JWT themselves, and none of
them knew about the cutoff, so a token the Gateway rejected after logout was still accepted
on those ports.

**Proof (written before the fix).** `DirectApiSessionCutoffTest` for User and Audit, and
`OwnerSessionCutoffTest` for the runtime, fail without the change. The Docker proof
`auth.logout-revokes-access-tokens` now logs out and then calls the Gateway and the direct
User and Audit ports with the same token. The owner-isolation proof does the same for the
runtime: Gateway 401, runtime 404.

**Fix.** The same check in each service's own filter, right after signature verification
and before scope checks (the Gateway's order):
- A revoked token gets 401 on User and Audit and the runtime's uniform no-store 404.
- Fail closed: a Redis error, timeout or malformed value returns 503. Allow decisions are
  never cached, and only signature-verified tokens cost a lookup.
- The lookup is a required constructor argument with no off switch. The runtime refuses to
  start with owner tokens enabled and no lookup.
- The test-only revocation seam stays disabled. This is a separate production hook.

**Trade-offs.** Redis is not durable, which is acceptable because a cutoff only matters until
the tokens it covers expire (at most an hour). A new login in the same second as a logout is
rejected once (one-second `iat` precision). Logging out one device makes the account's other
devices refresh once.

**Lesson.** A security control placed at the edge protects only what goes through the edge.
When every service verifies tokens itself, every service also has to honour revocation, and
the proof has to try each port, not just the front door.

---

## Design note: organizations and projects (tenancy)

Not a bug, but a likely design question. Tokens carry the active organization and the
account's role in it (OWNER, ADMIN or MEMBER). Identity owns organizations and members; the
runtime checks the claim itself, so it never trusts a header. The agreed rule for AI tasks
in an organization: every member can see them, and only the creator or an OWNER/ADMIN can
change them. The dashboard mirrors the role rules only to show or hide buttons; the server
enforces them. Known limits: the active organization is stored per account, so switching it
affects every device. Projects inside the runtime (step 4 of 4) are a narrowing label on tasks: the runtime stores the project id and filters by it, but does not verify the project exists, because access always comes from the verified organization and role, so a made-up id reveals nothing.

---

## Supply-chain work in the same period

- **Blind spot closed** ([#464](https://github.com/teldigi5-wq/aetheris-platform/pull/464)).
  Dependency scanning only saw libraries declared directly in each `pom.xml` (about 55).
  CycloneDX SBOMs now give OSV the full graph: 588 components, 0 known vulnerabilities.
- **Remove, don't pin** ([#458](https://github.com/teldigi5-wq/aetheris-platform/pull/458)).
  Alpine withdrew a pinned libxml2 fix, which broke the dashboard image build. The
  static dashboard uses no XML nginx modules, so those modules and libraries were
  removed. Their CVEs no longer apply at all.
- **Apply security updates, don't pin revisions** ([#478](https://github.com/teldigi5-wq/aetheris-platform/pull/478),
  [#479](https://github.com/teldigi5-wq/aetheris-platform/pull/479)). Alpine superseded a
  pinned OpenSSL revision, and the next day a HIGH BusyBox CVE (CVE-2026-140044) blocked
  every build at the Trivy gate. The dashboard image now runs `apk upgrade` against its
  pinned Alpine release: 0 findings at any severity, with the HIGH/CRITICAL gate as backstop.
- **Desktop dependency advisories** ([#462](https://github.com/teldigi5-wq/aetheris-platform/pull/462)).
  `cookie` 0.18.3 and `url` 2.5.9 (RUSTSEC-2026-0594, RUSTSEC-2026-0592), changing the
  lockfile only.
- **Secrets.** A full-history scan of both repositories found no real credentials.
  GitHub secret scanning and push protection are enabled.
