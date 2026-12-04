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

## Known gaps

- Gateway traffic only; direct service ports (loopback/internal) still accept
  a token until it expires (15 minutes by default).
- Redis is not durable; acceptable because every cutoff is only needed until
  the tokens it covers expire (at most one hour).
- Logging out one device forces the account's other devices to refresh once.
- One-second `iat` precision: a new login in the same second as a logout is
  rejected once.

## Proof

`core-runtime-proof` check `auth.logout-revokes-access-tokens`; Gateway unit
tests `SessionCutoffFilterTest` (revoked, allowed, fail-closed, downstream
errors not masked).
