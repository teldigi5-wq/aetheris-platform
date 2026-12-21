import assert from 'node:assert/strict';
import { test } from 'node:test';
import { TASKS_URL, keepFilterIfPresent, parseProjectChoice, projectLabel, tasksUrl } from '../src/projectFilter.ts';

const projects = [{ id: 5, name: 'Red' }, { id: 6, name: 'Blue' }];

test('the task list URL carries a project only when one is chosen', () => {
  assert.equal(TASKS_URL, '/api/orchestrator/tasks');
  assert.equal(tasksUrl(null), '/api/orchestrator/tasks');
  assert.equal(tasksUrl(5), '/api/orchestrator/tasks?projectId=5');
});

test('an invalid project id never reaches the URL', () => {
  for (const bad of [0, -1, 1.5, Number.NaN, Number.POSITIVE_INFINITY, Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(tasksUrl(bad), '/api/orchestrator/tasks', String(bad));
  }
});

test('the dropdown value becomes a positive whole number or "all projects"', () => {
  assert.equal(parseProjectChoice(''), null);
  assert.equal(parseProjectChoice('all'), null);
  assert.equal(parseProjectChoice('6'), 6);
  for (const bad of ['0', '-2', '3.5', '1e3', ' 7', '7 ', 'abc', '9007199254740993']) {
    assert.equal(parseProjectChoice(bad), null, bad);
  }
});

test('a task shows its project name, a neutral tag for an unknown id, and nothing without a project', () => {
  assert.equal(projectLabel(projects, 5), 'Red');
  assert.equal(projectLabel(projects, 99), 'Project #99');
  assert.equal(projectLabel(projects, null), null);
  assert.equal(projectLabel(projects, undefined), null);
  assert.equal(projectLabel([], 5), 'Project #5');
});

test('the filter resets when the chosen project is not in the active organization', () => {
  assert.equal(keepFilterIfPresent(5, projects), 5);
  assert.equal(keepFilterIfPresent(77, projects), null);
  assert.equal(keepFilterIfPresent(5, []), null);
  assert.equal(keepFilterIfPresent(null, projects), null);
});
