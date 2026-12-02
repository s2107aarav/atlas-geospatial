import { useState } from 'react';
import { apiClient as axios } from '../http';
import { Badge, Button, Card, EmptyState, inputCls } from './ui';

// evidence-sufficiency planner with a human gate.
// Propose → analyst approves/rejects (completing params) → bound collectors
// execute → ledger stores → recompute snapshot. Reserved kinds refuse execution.
const STATUS_TONE = { PROPOSED: 'amber', APPROVED: 'blue', EXECUTING: 'amber', REJECTED: 'gray', EXECUTED: 'green', FAILED: 'red' };

export default function PlanCard({ invId, apiBase, setMsg, loadAll }) {
  const [actions, setActions] = useState([]);
  const [recompute, setRecompute] = useState(null);
  const [analyst, setAnalyst] = useState('');
  const [busy, setBusy] = useState(false);
  const [parameters, setParameters] = useState({});

  const refresh = async () => {
    if (!invId) return;
    try {
      const r = await axios.get(`${apiBase}/investigations/${invId}/plan`);
      setActions(r.data || []);
    } catch { /* ignore — backend may predate Phase 11 */ }
  };

  // Manual load only (NboCard pattern — no auto-fetch effects).

  const run = async (fn, okMsg) => {
    setBusy(true);
    try {
      await fn();
      if (okMsg) setMsg(okMsg);
      await refresh();
      loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || err.message || 'Plan action failed'); } finally { setBusy(false); }
  };

  const decide = (a, approve, params) => run(async () => {
    if (!analyst.trim()) throw new Error('Analyst name required to decide');
    if (approve) {
      try { params = JSON.parse(parameters[a.id] ?? (typeof a.params === 'string' ? a.params : JSON.stringify(a.params || {}))); }
      catch { throw new Error('Collection parameters must be valid JSON'); }
      if (!params || Array.isArray(params) || typeof params !== 'object') throw new Error('Collection parameters must be an object');
    }
    await axios.post(`${apiBase}/investigations/${invId}/plan/actions/${a.id}/decide`,
      { approve, analyst: analyst.trim(), ...(params ? { params } : {}) });
  });

  if (!invId) return null;
  return (
    <Card
      title={`Collection plan (${actions.filter(a => a.status === 'PROPOSED').length} proposed)`}
      description="Review the parameters and approve collection before execution. STAC, GDELT, weather, Overpass, and FIRMS are supported; ADS-B and AIS require a configured collector."
      action={<span className="flex gap-2">
        <Button disabled={busy} onClick={() => refresh()} className="h-7 text-xs">Refresh</Button>
        <Button disabled={busy} onClick={() => run(async () => {
          await axios.post(`${apiBase}/investigations/${invId}/plan/propose`, {});
        }, 'Proposed actions')} className="h-7 text-xs">Propose</Button>
      </span>}
    >
      <div className="flex gap-2 items-center mb-2">
        <input value={analyst} onChange={(e) => setAnalyst(e.target.value)} placeholder="Analyst (required to decide)"
          aria-label="Analyst" className={`${inputCls} w-56`} />
        <Button disabled={busy} onClick={() => run(async () => {
          const r = await axios.get(`${apiBase}/investigations/${invId}/plan/recompute`);
          setRecompute(r.data);
        })} className="h-7 text-xs">Recompute</Button>
      </div>
      {recompute && (
        <div className="text-[11px] text-tactical-muted mb-2">
          {recompute.method} · open gaps {recompute.openGaps} · contradictions {recompute.contradictions} · actions {recompute.actions}
        </div>
      )}
      <div className="flex flex-col gap-2 text-xs">
        {actions.map(a => (
          <div key={a.id} className="text-tactical-text bg-tactical-dark border border-tactical-border rounded p-2">
            <div>
              <Badge tone={STATUS_TONE[a.status] || 'gray'}>{a.status}</Badge>{' '}
              <strong>{a.kind}</strong> <span className="text-tactical-muted">gain {a.expectedGain}</span>
            </div>
            <div className="mt-1">{a.rationale}</div>
            {a.params && a.params !== '{}' && (
              <pre className="mt-1 overflow-x-auto text-[11px]">{a.params}</pre>
            )}
            {a.error && <div className="text-tactical-danger mt-1">{a.error}</div>}
            {a.resultEvidence && a.resultEvidence.length > 0 && (
              <div className="text-tactical-muted mt-1">→ {a.resultEvidence.length} evidence row(s)</div>
            )}
            {a.status === 'PROPOSED' && (
              <div className="flex flex-col gap-2 mt-1">
                <label className="text-tactical-muted">Collection parameters
                  <textarea aria-label={`Parameters for ${a.kind}`} className={`${inputCls} w-full mt-1`} rows={4}
                    value={parameters[a.id] ?? (typeof a.params === 'string' ? a.params : JSON.stringify(a.params || {}, null, 2))}
                    onChange={event => setParameters(previous => ({ ...previous, [a.id]: event.target.value }))} />
                </label>
                <Button disabled={busy} onClick={() => decide(a, true)} className="h-6 text-[11px]">Approve</Button>
                <Button disabled={busy} onClick={() => decide(a, false)} className="h-6 text-[11px]">Reject</Button>
              </div>
            )}
            {a.status === 'APPROVED' && (
              <div className="mt-1">
                <Button disabled={busy} onClick={() => run(async () => {
                  await axios.post(`${apiBase}/investigations/${invId}/plan/actions/${a.id}/execute`, {});
                })}>Execute</Button>
              </div>
            )}
          </div>
        ))}
        {actions.length === 0 && <EmptyState>No planned actions — propose from hypotheses and gaps.</EmptyState>}
      </div>
    </Card>
  );
}
