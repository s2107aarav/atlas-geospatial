import { describe, expect, it } from 'vitest';
import { loadWorkspacePanes } from './workspaceLoad';

function pane(name, load, unpack = value => value) {
  return { name, load, unpack, fallback: [] };
}

describe('investigation workspace loading', () => {
  it('retains evidence when an optional graph endpoint fails', async () => {
    const data = await loadWorkspacePanes([
      pane('evidence', async () => [{ id: 'evidence-1' }]),
      pane('graph', async () => { throw new Error('Unavailable'); }),
    ], () => true);
    expect(data).toEqual([
      { name: 'evidence', available: true, value: [{ id: 'evidence-1' }] },
      { name: 'graph', available: false, value: [] },
    ]);
  });

  it('discards an earlier case response that finishes after a new selection', async () => {
    let selected = 'case-a';
    let finishOldCase;
    const old = loadWorkspacePanes([
      pane('evidence', () => new Promise(resolve => { finishOldCase = resolve; })),
    ], () => selected === 'case-a');
    selected = 'case-b';
    const current = await loadWorkspacePanes([
      pane('evidence', async () => ['case-b-evidence']),
    ], () => selected === 'case-b');
    finishOldCase(['case-a-evidence']);
    expect(await old).toBeNull();
    expect(current[0].value).toEqual(['case-b-evidence']);
  });

  it('isolates malformed optional responses as unavailable sections', async () => {
    const result = await loadWorkspacePanes([
      pane('contradictions', async () => null, value => value.findings),
      pane('hypotheses', async () => ['hypothesis-1']),
    ], () => true);
    expect(result[0].available).toBe(false);
    expect(result[1].value).toEqual(['hypothesis-1']);
  });
});
