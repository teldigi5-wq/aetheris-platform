# Instant logout (practical revocation)

**Owner approval:** granted 2026-12-04 by the repository owner (teldigi5-wq)
for this practical design. The B62G revocation track stays NO_GO and its
test-only Gateway seam (`TestOnlyReactiveRevocation`) is **not** enabled.

## How it works

1. On **logout** and on **refresh-token reuse**, Identity writes
   `aetheris:auth:not-before:<uid>` = the next whole epoch second to Redis,
   with a TTL of 3600 s + 120 s (just above the access-token ceiling).
2. `SessionCutoffFilter` runs right after the Gateway's JWT verification
   (order -99) and rejects a token whose signed `iat` is earlier (401,
   `no-store`).
3. Other devices of the same account get one 401 and refresh transparently
   (single-flight refresh, #471); a revoked session cannot refresh.

Safety rules (taken from the B62-G6 seam): nonblocking reactive lookup,
200 ms timeout, no cached allow decision, fail closed (lookup error, timeout or
malformed value: 503). Logout surfaces a Redis write failure so the client can
retry; refresh-token reuse logs it and still revokes the sessions in
PostgreSQL.

## Direct ports (User and Audit)

User and Audit verify the bearer token themselves and no longer rely on the
Gateway alone. Right after the signature, issuer, audience and lifetime checks
(before role and scope checks, the same order as the Gateway) the filter reads
`aetheris:auth:not-before:<uid>` from Redis and returns 401 `Session revoked`
when the signed `iat` is earlier. Same safety rules: only signature-verified
tokens cost a lookup, no cached allow decision, Redis command timeout 500 ms,
and fail closed: a lookup error, timeout or malformed value returns 503. The
filter's Spring constructor requires the lookup, and there is no setting that
turns it off. This is a separate production hook; the B62-G5 test-only seam is
unchanged and stays disabled. Audit gained a Redis dependency, connection
settings and (Compose, Helm) network access to Redis; Helm now also gives
Identity its Redis settings and network access, which #487 needed.

The AI runtime (a separate repository, certified here from b465f621) does the
same in `OwnerlessTaskMissionHttpFilter`, with the runtime's uniform no-store
404 for a revoked token and 503 when the lookup fails. When owner tokens are
enabled the runtime refuses to start without the lookup. Compose gives the
runtime container the same authenticated Redis; Helm does not deploy the runtime.

## Known gaps

- Direct ports: User (8081), Audit (8083) and the AI runtime (8090, runtime
  b465f621 and later) enforce the same cutoff in their own filters (see below).
  No service port accepts a logged-out token any more.
- Redis is not durable; acceptable because every cutoff is only needed until
  the tokens it covers expire (at most one hour).
- Logging out one device forces the account's other devices to refresh once.
- One-second `iat` precision: a new login in the same second as a logout is
  rejected once.

## Proof

`core-runtime-proof` check `auth.logout-revokes-access-tokens` (Gateway and the direct User and Audit ports) and, in the owner-isolation proofs, the runtime's direct port; Gateway unit
tests `SessionCutoffFilterTest` (revoked, allowed, fail-closed, downstream
errors not masked); `DirectApiSessionCutoffTest` in User and Audit.
