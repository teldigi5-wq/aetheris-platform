# Identity and User: versioned Flyway baselines

**Owner approval:** granted 2026-12-02 by the repository owner (teldigi5-wq) for
exactly two baseline migrations:

- `identity-service/src/main/resources/db/migration/identity/V1__identity_baseline.sql`
- `user-service/src/main/resources/db/migration/users/V1__users_baseline.sql`

The S0-E6M and S0-E6N gates now allow only that exact Identity file (pinned by
Git blob hash) and still forbid any runtime-authentication schema
(E6J/E6N session ledger, review registry). The E6N manifest's
`owner_approved: false` is unchanged: it refers to the E6N runtime-session
migration, which remains unapproved.

## What changed

| | Before | After |
|---|---|---|
| Schema owner | Hibernate `ddl-auto: update` in every compose file | Flyway V1 per service; Hibernate `validate` |
| History | none | `flyway_identity_schema_history`, `flyway_users_schema_history` |
| Drift | silently altered | startup fails (Hibernate validate) |

## Why `baseline-on-migrate: true`

Identity and User share the `public` schema and start concurrently. With
`baseline-on-migrate: false`, whichever service starts second would see a
non-empty schema without its own history table and refuse to start, even on a
fresh install. (Audit avoids this with its own `audit` schema.) So both use
baseline version `0` with an idempotent V1 (`CREATE … IF NOT EXISTS`):

- **fresh database:** V1 creates the tables;
- **existing Hibernate-created database:** Flyway records baseline 0, V1 is a
  no-op, data is untouched, and Hibernate `validate` confirms the columns.

No manual baseline step is needed for existing local installs.

## Proof

`.github/workflows/identity-user-flyway-pg16-proof.yml` runs the real service
images on PostgreSQL 16 in three scenarios: fresh database with concurrent
start; adoption of an existing Hibernate-shaped database with live rows
(candidate #247 DDL, CI-proven catalog-equal to Hibernate); and a drifted
schema, where Identity must fail closed.

## V2: organizations (owner-approved 2026-12-07)

`identity/V2__organizations.sql` adds organizations, memberships and projects
and backfills one personal organization per existing account (tenancy,
issue #251). The S0-E6M/E6N gates and rehearsal scripts now allow exactly V1
and V2, each pinned by Git blob hash, and still reject runtime-auth schemas.

## Adding a migration later

Add `V2__…sql` next to V1 and, for Identity, update the allowlist and pinned
hash in the two gates in the same reviewed PR.
