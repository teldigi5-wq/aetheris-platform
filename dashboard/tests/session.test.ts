import assert from 'node:assert/strict';
import { test } from 'node:test';
import { singleFlightRotation } from '../src/session.ts';

type S = { refreshToken: string; token: string };

function fakeIdentity() {
  const presented: string[] = [];
  let n = 0;
  const rotate = async (current: S): Promise<S | null> => {
    presented.push(current.refreshToken);
    await new Promise((resolve) => setTimeout(resolve, 5));
    n += 1;
    return { refreshToken: `refresh-${n}`, token: `access-${n}` };
  };
  return { rotate, presented };
}

test('twenty-one parallel 401s share one rotation', async () => {
  const identity = fakeIdentity();
  const rotate = singleFlightRotation(identity.rotate);
  const stale: S = { refreshToken: 'refresh-0', token: 'access-0' };
  const results = await Promise.all(Array.from({ length: 21 }, () => rotate(stale)));
  assert.deepEqual(identity.presented, ['refresh-0']);
  assert.ok(results.every((r) => r?.refreshToken === 'refresh-1'));
});

test('a late 401 with the old session never re-presents the rotated token', async () => {
  const identity = fakeIdentity();
  const rotate = singleFlightRotation(identity.rotate);
  const stale: S = { refreshToken: 'refresh-0', token: 'access-0' };
  const first = await rotate(stale);
  const late = await rotate(stale); // request that began before the rotation
  assert.deepEqual(identity.presented, ['refresh-0']);
  assert.equal(late?.refreshToken, first?.refreshToken);
});

test('the next expiry rotates the new token once', async () => {
  const identity = fakeIdentity();
  const rotate = singleFlightRotation(identity.rotate);
  const first = await rotate({ refreshToken: 'refresh-0', token: 'access-0' });
  await Promise.all([rotate(first!), rotate(first!)]);
  assert.deepEqual(identity.presented, ['refresh-0', 'refresh-1']);
});

test('a rejected (signed-out) rotation is shared, not retried', async () => {
  const presented: string[] = [];
  const rotate = singleFlightRotation(async (s: S) => { presented.push(s.refreshToken); return null; });
  const s: S = { refreshToken: 'revoked', token: 'x' };
  assert.deepEqual(await Promise.all([rotate(s), rotate(s)]), [null, null]);
  assert.equal(await rotate(s), null);
  assert.deepEqual(presented, ['revoked']);
});

test('a network failure may be retried', async () => {
  let calls = 0;
  const rotate = singleFlightRotation(async (s: S) => {
    calls += 1;
    if (calls === 1) throw new Error('offline');
    return { refreshToken: 'refresh-1', token: 'access-1' };
  });
  const s: S = { refreshToken: 'refresh-0', token: 'x' };
  await assert.rejects(rotate(s));
  assert.equal((await rotate(s))?.refreshToken, 'refresh-1');
  assert.equal(calls, 2);
});
