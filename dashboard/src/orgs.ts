// Organization client and role rules for the dashboard (tenancy 3/4).
//
// The server (Identity /api/orgs) is the authority. The rules below only decide
// which buttons to show, and mirror OrganizationService so a button is never
// offered that Identity would refuse. Nothing here grants access.

export type OrgRole = 'OWNER' | 'ADMIN' | 'MEMBER';
export type OrgView = { id: number; name: string; personal: boolean; role: OrgRole };
export type MemberView = { accountId: number; name: string; email: string; role: OrgRole };
export type ProjectView = { id: number; name: string };
export type SwitchResponse = {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
  organizationId: number;
  organizationRole: OrgRole;
};

/** A protected fetch: resolves to null when the session could not be refreshed. */
export type Call = (url: string, init?: RequestInit) => Promise<Response | null>;

export class OrgApiError extends Error {
  readonly status: number;
  constructor(status: number) {
    super(`organization request failed (${status})`);
    this.name = 'OrgApiError';
    this.status = status;
  }
}

const JSON_HEADERS = { 'Content-Type': 'application/json' };

export function createOrgApi(call: Call) {
  async function send<T>(url: string, init?: RequestInit): Promise<T> {
    const response = await call(url, init);
    if (!response) throw new OrgApiError(401);
    if (!response.ok) throw new OrgApiError(response.status);
    if (response.status === 204) return undefined as T;
    return (await response.json()) as T;
  }
  const post = (url: string, body: unknown) => ({ url, init: { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify(body) } });
  return {
    list: () => send<OrgView[]>('/api/orgs'),
    create: (name: string) => {
      const r = post('/api/orgs', { name });
      return send<OrgView>(r.url, r.init);
    },
    members: (id: number) => send<MemberView[]>(`/api/orgs/${id}/members`),
    addMember: (id: number, email: string, role: OrgRole) => {
      const r = post(`/api/orgs/${id}/members`, { email, role });
      return send<MemberView>(r.url, r.init);
    },
    removeMember: (id: number, accountId: number) =>
      send<void>(`/api/orgs/${id}/members/${accountId}`, { method: 'DELETE' }),
    projects: (id: number) => send<ProjectView[]>(`/api/orgs/${id}/projects`),
    createProject: (id: number, name: string) => {
      const r = post(`/api/orgs/${id}/projects`, { name });
      return send<ProjectView>(r.url, r.init);
    },
    switchTo: (id: number) => {
      const r = post(`/api/orgs/${id}/switch`, {});
      return send<SwitchResponse>(r.url, r.init);
    },
  };
}

/** Switching returns a new access token only; the refresh token and account stay. */
export function applyOrgSwitch<S extends { token: string }>(session: S, response: SwitchResponse): S & { activeOrganization: { id: number; role: OrgRole } } {
  return {
    ...session,
    token: response.accessToken,
    activeOrganization: { id: response.organizationId, role: response.organizationRole },
  };
}

const canManage = (role: OrgRole) => role === 'OWNER' || role === 'ADMIN';

export const canAddMembers = (org: OrgView) => canManage(org.role) && !org.personal;
export const canCreateProject = (org: OrgView) => canManage(org.role);

export function grantableRoles(org: OrgView): OrgRole[] {
  if (!canAddMembers(org)) return [];
  return org.role === 'OWNER' ? ['ADMIN', 'MEMBER'] : ['MEMBER'];
}

export function canRemoveMember(org: OrgView, actorAccountId: number, target: MemberView): boolean {
  if (target.role === 'OWNER') return false;
  if (target.accountId === actorAccountId) return true;
  if (!canManage(org.role)) return false;
  return !(target.role === 'ADMIN' && org.role !== 'OWNER');
}

export function describeOrgError(error: unknown): string {
  const status = error instanceof OrgApiError ? error.status : 0;
  if (status === 401) return 'Please sign in again.';
  if (status === 403) return 'You do not have permission to do that in this organization.';
  if (status === 404) return 'That organization or person was not found, or is no longer available.';
  if (status === 409) return 'That change conflicts with the current state. Refresh and try again.';
  return 'Something went wrong. Please try again.';
}

/**
 * The organization id in the access token's `org` claim. DISPLAY ONLY: the
 * token is not verified here and nothing is authorized from this value. Every
 * service verifies the signature itself.
 */
export function activeOrgIdFromToken(token: string): number | null {
  try {
    const part = token.split('.')[1];
    if (!part) return null;
    const base64 = part.replace(/-/g, '+').replace(/_/g, '/');
    const claims = JSON.parse(decodeURIComponent(escape(atob(base64)))) as { org?: unknown };
    const id = typeof claims.org === 'string' ? Number(claims.org) : claims.org;
    return typeof id === 'number' && Number.isSafeInteger(id) && id > 0 ? id : null;
  } catch {
    return null;
  }
}
