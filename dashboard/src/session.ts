// Single-flight refresh-token rotation for the dashboard.
//
// Identity treats a second use of a rotated refresh token as theft and revokes
// every session of the account (RFC 9700 4.14.2, PR #468). The dashboard loads
// ~20 endpoints in parallel, so when the access token expires they all receive
// 401 at once. Each must share ONE rotation, and a request that started before
// the rotation and fails after it must reuse that result too, never present the
// old refresh token again.

export type Rotate<S> = (current: S) => Promise<S | null>;

export function singleFlightRotation<S extends { refreshToken: string }>(rotate: Rotate<S>): Rotate<S> {
  // Current dashboard behaviour (to be fixed): every caller rotates independently.
  return rotate;
}
