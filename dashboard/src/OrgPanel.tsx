import { Building2, FolderKanban, UserMinus, UserPlus } from 'lucide-react';
import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import {
  activeOrgIdFromToken, canAddMembers, canCreateProject, canRemoveMember, createOrgApi, describeOrgError, grantableRoles,
  type Call, type MemberView, type OrgRole, type OrgView, type ProjectView, type SwitchResponse,
} from './orgs';

type Props = {
  call: Call;
  accountId: number;
  accessToken: string;
  onSwitched: (response: SwitchResponse) => void;
};

/** Organization switcher, members and projects. Identity enforces every rule; this only hides buttons it would refuse. */
export function OrgPanel({ call, accountId, accessToken, onSwitched }: Props) {
  const api = useMemo(() => createOrgApi(call), [call]);
  const [orgs, setOrgs] = useState<OrgView[]>([]);
  const [selected, setSelected] = useState<number | null>(null);
  const [members, setMembers] = useState<MemberView[]>([]);
  const [projects, setProjects] = useState<ProjectView[]>([]);
  const [note, setNote] = useState('');
  const activeId = activeOrgIdFromToken(accessToken);
  const org = orgs.find((o) => o.id === (selected ?? activeId)) ?? orgs[0];

  const fail = (error: unknown) => setNote(describeOrgError(error));
  const loadOrgs = useCallback(async () => { try { setOrgs(await api.list()); } catch (e) { fail(e); } }, [api]);
  useEffect(() => { void loadOrgs(); }, [loadOrgs]);
  const orgId = org?.id;
  const loadDetail = useCallback(async () => {
    if (orgId === undefined) return;
    try {
      const [m, p] = await Promise.all([api.members(orgId), api.projects(orgId)]);
      setMembers(m); setProjects(p); setNote('');
    } catch (e) { setMembers([]); setProjects([]); fail(e); }
  }, [api, orgId]);
  useEffect(() => { void loadDetail(); }, [loadDetail]);

  async function switchTo(id: number) { try { onSwitched(await api.switchTo(id)); setSelected(id); } catch (e) { fail(e); } }
  async function createOrg(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); const form = event.currentTarget; const name = String(new FormData(form).get('name') ?? '').trim(); if (!name) return;
    try { const created = await api.create(name); form.reset(); await loadOrgs(); setSelected(created.id); } catch (e) { fail(e); }
  }
  async function addMember(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); if (!org) return; const form = event.currentTarget; const f = new FormData(form);
    try { await api.addMember(org.id, String(f.get('email') ?? '').trim(), String(f.get('role')) as OrgRole); form.reset(); await loadDetail(); } catch (e) { fail(e); }
  }
  async function removeMember(m: MemberView) {
    if (!org || !window.confirm(m.accountId === accountId ? `Leave ${org.name}?` : `Remove ${m.name} from ${org.name}? Their sessions end immediately.`)) return;
    try { await api.removeMember(org.id, m.accountId); if (m.accountId === accountId) await loadOrgs(); await loadDetail(); } catch (e) { fail(e); }
  }
  async function addProject(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); if (!org) return; const form = event.currentTarget; const name = String(new FormData(form).get('name') ?? '').trim(); if (!name) return;
    try { await api.createProject(org.id, name); form.reset(); await loadDetail(); } catch (e) { fail(e); }
  }

  return <article className="panel orgPanel" aria-labelledby="org-heading">
    <div className="panelHead"><div><p className="eyebrow">TENANCY</p><h2 id="org-heading"><Building2 size={18}/> Organizations</h2></div><code>{orgs.length} orgs</code></div>
    {orgs.length === 0 ? <div className="empty compact">No organizations yet.</div> : <>
      <div className="orgSwitcher" role="group" aria-label="Switch organization">
        {orgs.map((o) => <button key={o.id} className={`miniButton${o.id === org?.id ? ' active' : ''}`} aria-pressed={o.id === activeId} onClick={() => void switchTo(o.id)}>{o.name}{o.personal ? ' (personal)' : ''} · {o.role}</button>)}
      </div>
      {org && <>
        <h3>Members</h3>
        <div className="table">{members.map((m) => <div className="row" key={m.accountId}><strong>{m.name}</strong><span>{m.email}</span><code>{m.role}</code>
          {canRemoveMember(org, accountId, m) && <button className="miniButton dangerMini" onClick={() => void removeMember(m)} aria-label={m.accountId === accountId ? 'Leave organization' : `Remove ${m.name}`}><UserMinus size={14}/>{m.accountId === accountId ? 'Leave' : 'Remove'}</button>}</div>)}</div>
        {canAddMembers(org) && <form className="compactForm" onSubmit={addMember}><input name="email" type="email" required maxLength={180} placeholder="Teammate's email"/><select name="role" defaultValue="MEMBER" aria-label="Role">{grantableRoles(org).map((r) => <option key={r}>{r}</option>)}</select><button type="submit"><UserPlus size={15}/>Add</button></form>}
        {org.personal && <p className="message">A personal organization has only you. Create a team organization to add people.</p>}
        <h3><FolderKanban size={16}/> Projects</h3>
        {projects.length === 0 ? <div className="empty compact">No projects yet.</div> : <ul className="plainList">{projects.map((p) => <li key={p.id}>{p.name}</li>)}</ul>}
        {canCreateProject(org) && <form className="compactForm" onSubmit={addProject}><input name="name" required maxLength={100} placeholder="Project name"/><button type="submit">Create</button></form>}
      </>}
    </>}
    <form className="compactForm" onSubmit={createOrg}><input name="name" required maxLength={100} placeholder="New organization name"/><button type="submit">Create organization</button></form>
    {note && <p className="message" role="status">{note}</p>}
  </article>;
}
