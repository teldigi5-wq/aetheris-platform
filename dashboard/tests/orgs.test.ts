import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  OrgApiError,
  applyOrgSwitch,
  canAddMembers,
  canCreateProject,
  canRemoveMember,
  activeOrgIdFromToken,
  createOrgApi,
  describeOrgError,
  grantableRoles,
  type OrgView,
} from '../src/orgs.ts';

type Call = { url: string; method: string; body?: unknown };

function fakeServer(handler: (c: Call) => { status: number; json?: unknown } | null) {
  const calls: Call[] = [];
  const call = async (url: string, init: RequestInit = {}): Promise<Response | null> => {
    const c: Call = { url, method: init.method ?? 'GET', body: init.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(c);
    const out = handler(c);
    if (!out) return null;
    return new Response(out.json === undefined ? null : JSON.stringify(out.json), {
      status: out.status,
      headers: { 'Content-Type': 'application/json' },
    });
  };
  return { call, calls };
}

const org = (role: OrgView['role'], personal = false): OrgView => ({ id: 7, name: 'Acme', personal, role });

test('lists my organizations from GET /api/orgs', async () => {
  const s = fakeServer(() => ({ status: 200, json: [org('OWNER', true)] }));
  const orgs = await createOrgApi(s.call).list();
  assert.equal(orgs.length, 1);
  assert.deepEqual(s.calls[0], { url: '/api/orgs', method: 'GET', body: undefined });
});

test('adds a member with the chosen role', async () => {
  const s = fakeServer(() => ({ status: 200, json: { accountId: 3, name: 'Bo', email: 'bo@x.io', role: 'MEMBER' } }));
  await createOrgApi(s.call).addMember(7, 'bo@x.io', 'MEMBER');
  assert.deepEqual(s.calls[0], { url: '/api/orgs/7/members', method: 'POST', body: { email: 'bo@x.io', role: 'MEMBER' } });
});

test('removes a member with DELETE and accepts 204', async () => {
  const s = fakeServer(() => ({ status: 204 }));
  await createOrgApi(s.call).removeMember(7, 3);
  assert.deepEqual(s.calls[0], { url: '/api/orgs/7/members/3', method: 'DELETE', body: undefined });
});

test('creates organizations and projects', async () => {
  const s = fakeServer((c) => ({ status: 200, json: c.url === '/api/orgs' ? org('OWNER') : { id: 1, name: 'Site' } }));
  const api = createOrgApi(s.call);
  await api.create('Acme');
  await api.createProject(7, 'Site');
  assert.deepEqual(s.calls.map((c) => [c.url, c.body]), [
    ['/api/orgs', { name: 'Acme' }],
    ['/api/orgs/7/projects', { name: 'Site' }],
  ]);
});

test('errors carry the HTTP status so the UI can explain 403 and 404', async () => {
  const s = fakeServer(() => ({ status: 403, json: { message: 'no' } }));
  await assert.rejects(createOrgApi(s.call).members(7), (e: unknown) => e instanceof OrgApiError && e.status === 403);
});

test('an expired session (no response) surfaces as 401 instead of a crash', async () => {
  const s = fakeServer(() => null);
  await assert.rejects(createOrgApi(s.call).list(), (e: unknown) => e instanceof OrgApiError && e.status === 401);
});

test('switching organization swaps only the access token and records the active org', () => {
  const session = { token: 'old', refreshToken: 'r1', account: { id: 1 } };
  const next = applyOrgSwitch(session, { accessToken: 'new', tokenType: 'Bearer', expiresInSeconds: 900, organizationId: 7, organizationRole: 'ADMIN' });
  assert.equal(next.token, 'new');
  assert.equal(next.refreshToken, 'r1');
  assert.deepEqual(next.account, { id: 1 });
  assert.deepEqual(next.activeOrganization, { id: 7, role: 'ADMIN' });
  assert.equal(session.token, 'old', 'the input session is not mutated');
});

test('who may add members: owners and admins, never in a personal organization', () => {
  assert.equal(canAddMembers(org('OWNER')), true);
  assert.equal(canAddMembers(org('ADMIN')), true);
  assert.equal(canAddMembers(org('MEMBER')), false);
  assert.equal(canAddMembers(org('OWNER', true)), false);
});

test('only an owner may grant ADMIN; owners are never grantable', () => {
  assert.deepEqual(grantableRoles(org('OWNER')), ['ADMIN', 'MEMBER']);
  assert.deepEqual(grantableRoles(org('ADMIN')), ['MEMBER']);
  assert.deepEqual(grantableRoles(org('MEMBER')), []);
});

test('who may remove whom, mirroring Identity: owner never; admin only members; anyone may leave', () => {
  const me = 10;
  const m = (accountId: number, role: OrgView['role']) => ({ accountId, name: 'n', email: 'e@x.io', role });
  assert.equal(canRemoveMember(org('OWNER'), me, m(2, 'ADMIN')), true);
  assert.equal(canRemoveMember(org('OWNER'), me, m(2, 'OWNER')), false);
  assert.equal(canRemoveMember(org('ADMIN'), me, m(2, 'MEMBER')), true);
  assert.equal(canRemoveMember(org('ADMIN'), me, m(2, 'ADMIN')), false);
  assert.equal(canRemoveMember(org('MEMBER'), me, m(2, 'MEMBER')), false);
  assert.equal(canRemoveMember(org('MEMBER'), me, m(me, 'MEMBER')), true, 'a member can leave');
  assert.equal(canRemoveMember(org('OWNER'), me, m(me, 'OWNER')), false, 'the owner cannot be removed, even by themselves');
});

test('only owners and admins create projects', () => {
  assert.equal(canCreateProject(org('OWNER')), true);
  assert.equal(canCreateProject(org('ADMIN')), true);
  assert.equal(canCreateProject(org('MEMBER')), false);
});

test('error text is calm and never echoes server internals', () => {
  assert.match(describeOrgError(new OrgApiError(403)), /permission/i);
  assert.match(describeOrgError(new OrgApiError(404)), /not found|no longer/i);
  assert.match(describeOrgError(new OrgApiError(401)), /sign in/i);
  assert.doesNotMatch(describeOrgError(new OrgApiError(500)), /500|exception|stack/i);
  assert.doesNotMatch(describeOrgError(new Error('SQLSTATE 23505 at com.x.Y')), /SQLSTATE|com\.x/);
});

function fakeJwt(payload: unknown) {
  const b64 = (v: unknown) => Buffer.from(JSON.stringify(v)).toString('base64url');
  return `${b64({ alg: 'RS256' })}.${b64(payload)}.signature`;
}

test('the active organization is read from the token claim for display only', () => {
  assert.equal(activeOrgIdFromToken(fakeJwt({ org: 7, orgRole: 'ADMIN' })), 7);
  assert.equal(activeOrgIdFromToken(fakeJwt({ org: '12' })), 12);
});

test('a missing, malformed or hostile token yields no active organization', () => {
  assert.equal(activeOrgIdFromToken(fakeJwt({ sub: 'x' })), null);
  assert.equal(activeOrgIdFromToken(fakeJwt({ org: -1 })), null);
  assert.equal(activeOrgIdFromToken(fakeJwt({ org: 'abc' })), null);
  assert.equal(activeOrgIdFromToken('not-a-token'), null);
  assert.equal(activeOrgIdFromToken('a.%%%.c'), null);
  assert.equal(activeOrgIdFromToken(''), null);
});
