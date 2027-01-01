# Internal mTLS plan

**28 December 2026 · Stages A, B and C implemented, Stage D partly (PostgreSQL and Redis), all opt-in · Stage45 NO_GO · no deployment change.**

This plan covers the one gap the README keeps open: *Internal mTLS between services, beyond the CI prototypes.* It stages the work so every step is small, provable in CI and reversible. Stages A, B and C, and Stage D for PostgreSQL and Redis, are implemented as opt-in profiles; the other stages are not, and the README checklist item stays open until the whole path ships with proof.

## Where we are

Verified in this repository:

- **A default-deny workload policy exists in Identity.** `RuntimeExchangeGatewayWorkloadPolicy` refuses every request unless the operator enables it, the connector requires client certificates (`client-auth=need`) against a restricted trust store, and the peer presents the exact Gateway SPIFFE URI SAN, a valid non-CA leaf with `clientAuth` EKU. It never trusts forwarded-certificate headers. See [S0-E6H](S0_E6H_INTERNAL_GATEWAY_MTLS_WORKLOAD_GATE_20261030.md).
- **Real TLS handshakes are proven, but only on a minimal test server.** `RealIdentityHttpsMutualTlsWorkloadTest` runs an embedded Tomcat connector with an ephemeral synthetic CA and shows four outcomes: the exact Gateway certificate succeeds; no client certificate and an unrelated CA are refused at the handshake; a trusted CA with the wrong SPIFFE ID gets HTTP 403. See [S0-E6I](S0_E6I_REAL_IDENTITY_HTTPS_MTLS_LAB_20261030.md).
- **PostgreSQL 16 TLS rehearsals exist** (S0-E6M and S0-E6N) in disposable CI environments.
- **Helm isolates the backends by network policy.** `deploy/helm/aetheris/templates/10-ingress-network-policies.yaml` limits who can reach them.

Not true today, and this plan must not blur it:

- The default stack is plain HTTP between services. The Gateway routes to `http://identity-service:8082`, `http://user-service:8081` and `http://audit-service:8083` (`gateway/src/main/resources/application.yml`), and the orchestrator is reached at `http://orchestrator-service:8090`. The Compose JDBC URLs have no TLS parameters.
- The E6H/E6I policy is not wired to a production listener. Identity can run with client authentication only when an operator opts in (Stage A); no default or deployed profile does. User and Audit can do the same (Stage C); the orchestrator has no such policy.
- No certificate authority custody, rotation or revocation process exists.

## What mTLS adds, and what it does not replace

mTLS does not replace JWT. Every service still verifies the bearer token, the logout cutoff and the organization claims, and those checks stay exactly as they are.

What mTLS adds on top:

- **Workload identity.** A backend can require that the caller is the Gateway workload, not just any pod that holds a valid user token. Today the User and Audit direct ports accept a valid token from anyone who can reach the port.
- **Confidentiality in transit.** Tokens and request bodies stop crossing the internal network in clear text.
- **No identity by header.** The policy already refuses forwarded-certificate headers; transport identity comes from the handshake only.

What it does not do: authorize a user, revoke a token, or protect a host that is already compromised. Exposure today is limited by JWT checks on every service and by Helm ingress isolation; this plan reduces the remaining internal risk, it does not claim a hole is open.

## Edges to protect

| Edge | Today | Target |
|---|---|---|
| Browser to Gateway | TLS terminates at the operator's ingress | Out of scope |
| Gateway to Identity, User, Audit | Plain HTTP | mTLS, exact Gateway SPIFFE ID (Stages A to C) |
| Services to PostgreSQL | Plain JDBC in Compose; TLS rehearsed in CI | TLS with certificate verification, per-service roles (Stage D) |
| Services to RabbitMQ | Plain AMQP | TLS (Stage D) |
| Services to Redis | Password authentication | TLS added (Stage D) |
| Gateway and Identity to the AI runtime | Plain HTTP, token-verified | mTLS, requires a runtime change and certification (Stage F) |

## Staged rollout

Each stage is opt-in behind a Compose profile or Helm value, default off, and must leave the default stack unchanged.

### Stage A — Identity listener, real service

Run the actual Identity Spring Boot application, not a minimal test connector, with `client-auth=need`, a restricted test CA and the E6H policy enabled. Use a throwaway CA generated per CI run.

Failing-first proof: the E6I four-case matrix (success, no certificate, unrelated CA, wrong SPIFFE ID) fails against the real service until the listener and policy are wired; a fifth case shows the default profile still starts without TLS.

**Status (implemented in this stage, opt-in).** `WorkloadIdentityFilter` applies the workload policy to every Identity request when `aetheris.runtime-exchange.enforce-gateway-workload-on-all-requests=true`. It is off by default, so Compose and Helm behave exactly as before. Enabling it without the Gateway policy (TLS, `client-auth=need`, expected SPIFFE ID) stops the service from starting. The CI job `real-identity-application-mutual-tls` boots the real Identity application with a per-run synthetic CA and checks six cases: trusted Gateway certificate, no certificate with forged headers, unrelated CA, trusted CA with the wrong SPIFFE ID, enforcement without the policy, and the default plain-HTTP start.

Still not done after Stage A: there is no certificate custody, rotation or revocation, and nothing is deployed with this profile. The README item stays open.

### Stage B — Gateway outbound client

The Gateway presents its own SPIFFE certificate to Identity and uses `https://` for the Identity routes in the profile only.

Failing-first proof: with the profile on, a login through the Gateway fails until the outbound client and trust store are configured, and a Gateway without the certificate is refused by Identity.

**Status (implemented in this stage, opt-in).** The Identity route URI is now `aetheris.identity-uri` (`AETHERIS_IDENTITY_URI`), `http://identity-service:8082` by default, so Compose and Helm are unchanged. The `identity-mtls` profile (`application-identity-mtls.yml`) makes the Gateway present its workload certificate from a PKCS12 key store and trust only the configured CA. Every profile value is required, and `IdentityMtlsProfileGuard` refuses to start the Gateway if the profile is on with a non-https Identity URI. The CI job `real-gateway-to-real-identity-mutual-tls` starts the real Identity and the real Gateway as two processes with a per-run synthetic CA and checks five cases: a login through the Gateway with the trusted certificate reaches Identity (401 for bad credentials), a trusted CA with the wrong SPIFFE ID gets 403 from Identity, an unrelated-CA certificate and a Gateway with no certificate both get 503, and the profile with a plain-HTTP URI refuses to start.

Still not done after Stage B: only the Identity routes are covered. The User and Audit routes are covered by Stage C; the orchestrator route stays plain HTTP, there is no certificate custody, rotation or revocation, and nothing is deployed with this profile. The README item stays open.

### Stage C — User and Audit

Add the same fail-closed policy to User and Audit and switch their Gateway routes. The three services are separate Maven modules with no shared library, so the policy class is copied, as the JWT hardening in #510 was; a test per module pins identical behaviour.

Failing-first proof: for each service, the four-case matrix, plus a test that a valid user JWT sent directly without a client certificate is refused when the profile is on.

**Status (implemented in this stage, opt-in).** User and Audit each carry an identical copy of the workload filter (`WorkloadIdentityFilter`, switched on with `aetheris.workload.gateway-mtls-required=true` and pinned with `aetheris.workload.gateway-spiffe-id`). It runs before the JWT filter, so a valid user token without the Gateway certificate is refused, and the service will not start with the switch on unless TLS, `client-auth=need`, a trust store and a valid SPIFFE ID are configured. The Gateway reads the User and Audit URIs from `aetheris.user-uri` and `aetheris.audit-uri` (`AETHERIS_USER_URI`, `AETHERIS_AUDIT_URI`; plain HTTP by default) and the `user-audit-mtls` profile presents its workload certificate and refuses to start with a non-https URI. The CI job `real-user-audit-gateway-mutual-tls` starts the real Identity, User, Audit and Gateway as four processes with a per-run synthetic CA, mints a real ADMIN token through the real Identity, and checks fourteen cases: for each service a trusted certificate (200), a trusted CA with the wrong SPIFFE ID (403), a valid ADMIN token with no client certificate (refused at the handshake) and an unrelated-CA certificate (refused at the handshake); then the Gateway with the trusted certificate reaches User and Audit, with the wrong SPIFFE ID gets 403, with an unrelated-CA certificate or none gets 503, and the profile with a plain-HTTP URI refuses to start. No message broker runs in that job, so the event listeners only retry; the proof covers the HTTP boundary, not event delivery.

Still not done after Stage C: the orchestrator route stays plain HTTP (Stage F, which changes the runtime repository), the datastore work is only PostgreSQL and Redis (Stage D, RabbitMQ still open), there is no certificate custody, rotation or revocation, and nothing is deployed with these profiles. The README item stays open.

### Stage D — Datastores

Require TLS with server certificate verification for PostgreSQL, TLS for RabbitMQ and TLS for Redis, keeping the per-service database roles and the Redis password.

Failing-first proof: each service refuses to start against a plaintext datastore when the profile requires TLS, and starts against the TLS one.
Failing-first proof: each service refuses to start against a plaintext datastore when the profile requires TLS, and starts against the TLS one.

**Status (PostgreSQL and Redis implemented, opt-in; RabbitMQ not done).** The `datastore-tls` profile (`application-datastore-tls.yml`) switches Redis to TLS and trusts only the CA in `AETHERIS_DATASTORE_CA`; PostgreSQL is configured in the JDBC URL. In Identity, User and Audit, `DatastoreTlsGuard` refuses to start unless the URL has exactly one `sslmode=verify-full` and a `sslrootcert`, and Redis TLS is on; the Gateway's guard checks Redis TLS. Because the guard reads the effective values, an environment override that turns TLS off is caught. The CI job `real-services-on-tls-datastores` starts the real Identity, User, Audit and Gateway against a real TLS PostgreSQL 16 and a TLS-only Redis with a per-run synthetic CA and checks six cases: a bad login through the Gateway reaches Identity (401), the Gateway reaches User and Audit with a real ADMIN token (200), Identity refuses to start with an unverified PostgreSQL URL, Identity refuses to start with the wrong PostgreSQL root certificate, and a Gateway with the wrong Redis root certificate fails closed (503).

RabbitMQ TLS is **not** done: the broker container does not start on the hosted CI runner (an Erlang-cookie permission error), so there is no honest proof yet and no broker configuration was shipped. The per-service database roles and the Redis password are unchanged, and PostgreSQL still also accepts plaintext connections server-side; the guard only stops Aetheris services from using them.

### Stage E — Certificate lifecycle

Short-lived leaf certificates, reloaded without a restart through Spring SSL bundles, with expiry as the revocation mechanism. Document who holds the CA key.

Failing-first proof: an expired certificate is refused, a rotated certificate is accepted without a restart, and a certificate issued by the old CA is refused after trust rotation.

### Stage F — Helm and the AI runtime

Operator-supplied certificates (for example from cert-manager) in the Helm chart, with the network policies kept in place. Extend the same policy to the Gateway-to-runtime and Identity-to-runtime edges. This stage changes the runtime repository and needs its own certification and the owner's pre-release authorization.

Failing-first proof: Helm rendering fails closed when TLS is requested without certificate references, and the runtime refuses a caller without the Gateway workload certificate.

## Exit criteria for every stage

A stage is done only when all of these hold:

1. Its failing-first tests were committed first and failed for the stated reason.
2. The real service, not a mock, passes the handshake matrix in CI, and the Surefire report is checked so skipped tests fail the job.
3. The default profile still passes every existing check unchanged, including dependency locks and Stage 27 governance.
4. No secret, key or private CA material is committed; test CAs are generated per run.
5. The truth boundary is rewritten in this document: what is now proven and what still is not.

## What stays NO_GO

- No production, registry or customer-facing claim follows from any stage. Stage45 NO_GO, the B62-G5 seam and the Trivy HIGH/CRITICAL gates are untouched.
- Certificate authority custody, revocation lists and OCSP are not designed here; short lifetimes are the only revocation mechanism planned.
- Browser-to-ingress TLS, service meshes and hardware-backed keys are out of scope.
- Stage F touches the runtime and cannot ship without a runtime certification run.
