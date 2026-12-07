package io.aetheris.identity;

/**
 * Per-account "not before" cutoff for access tokens (owner-approved practical
 * revocation, 2026-12-04). After logout or refresh-token reuse, every access
 * token the account was issued before the cutoff is rejected at the Gateway.
 */
public interface SessionCutoffs {
    /** Rejects every access token of {@code accountId} issued up to now. */
    void revokeIssuedBefore(long accountId);

    /** Used where no store is wired (unit tests, slices). */
    SessionCutoffs NONE = accountId -> { };
}
