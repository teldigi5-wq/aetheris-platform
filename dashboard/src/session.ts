// Single-flight refresh-token rotation for the dashboard.
//
// Identity treats a second use of a rotated refresh token as theft and revokes
// every session of the account (RFC 9700 4.14.2, PR #468). The dashboard loads
// ~20 endpoints in parallel, so when the access token expires they all receive
// 401 at once. Each must share ONE rotation, and a request that started before
// the rotation and fails after it must reuse that result too, never present the
// old refresh token again.

export type Rotate<S> = (current: S) => Promise<S | null>;

const REMEMBERED_ROTATIONS = 8;

export function singleFlightRotation<S extends { refreshToken: string }>(rotate: Rotate<S>): Rotate<S> {
  // Keyed by the refresh token that was presented. Bounded and in memory only.
  const rotations = new Map<string, Promise<S | null>>();
  return (current) => {
    const existing = rotations.get(current.refreshToken);
    if (existing) return existing;
    const attempt = rotate(current);
    rotations.set(current.refreshToken, attempt);
    if (rotations.size > REMEMBERED_ROTATIONS) {
      rotations.delete(rotations.keys().next().value as string);
    }
    // A network error is not an answer from Identity: allow a later retry.
    attempt.catch(() => {
      if (rotations.get(current.refreshToken) === attempt) rotations.delete(current.refreshToken);
    });
    return attempt;
  };
}
