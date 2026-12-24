// Project filter for the task list (tenancy 4/4).
//
// A project is only a label on a task inside the verified organization. The
// runtime filters by it and never grants access from it, so nothing here is an
// authorization decision: these helpers only build a request and name things.
import type { ProjectView } from './orgs';

export const TASKS_URL = '/api/orchestrator/tasks';

const isProjectId = (id: number): boolean => Number.isSafeInteger(id) && id > 0;

/** The task list URL, narrowed to one project only when the id is a positive whole number. */
export function tasksUrl(projectId: number | null): string {
  return projectId !== null && isProjectId(projectId) ? `${TASKS_URL}?projectId=${projectId}` : TASKS_URL;
}

/** A dropdown value to a project id; "all projects" (or anything unusable) is null. */
export function parseProjectChoice(value: string): number | null {
  if (!/^[1-9][0-9]*$/.test(value)) return null;
  const id = Number(value);
  return isProjectId(id) ? id : null;
}

/** The text shown on a task: the project's name, a neutral tag for an id this organization does not list, or null. */
export function projectLabel(projects: ProjectView[], projectId: number | null | undefined): string | null {
  if (projectId === null || projectId === undefined) return null;
  return projects.find((p) => p.id === projectId)?.name ?? `Project #${projectId}`;
}

/** Keeps the chosen project only while the active organization still lists it. */
export function keepFilterIfPresent(filter: number | null, projects: ProjectView[]): number | null {
  return filter !== null && projects.some((p) => p.id === filter) ? filter : null;
}
