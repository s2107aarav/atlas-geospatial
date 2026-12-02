import { useState } from 'react';
import { fetchAchMatrix, rateAch } from '../api';
import { Button, Card, EmptyState, inputCls } from './ui';

const RATINGS = ['CC', 'C', 'N', 'I', 'II'];

/** ACH matrix with diagnosticity ranking + rating writer. Deterministic, no LLM. */
export default function AchPanel({ invId, hyps }) {
  const [matrix, setMatrix] = useState(null);
  const [msg, setMsg] = useState(null);
  const [form, setForm] = useState({ hypothesisId: '', evidenceId: '', rating: 'C', rationale: '' });

  const load = async () => {
    if (!invId) return;
    setMsg(null);
    try {
      setMatrix(await fetchAchMatrix(invId));
    } catch (err) {
      setMsg(err.response?.data?.error || 'ACH matrix failed — backend may predate 021');
    }
  };

  const submit = async () => {
    if (!form.hypothesisId || !form.evidenceId) { setMsg('Pick hypothesis + evidence id'); return; }
    try {
      await rateAch(form.hypothesisId, {
        evidenceId: form.evidenceId,
        rating: form.rating,
        rationale: form.rationale || undefined,
        analyst: 'analyst',
      });
      setForm({ hypothesisId: '', evidenceId: '', rating: 'C', rationale: '' });
      load();
    } catch (err) {
      setMsg(err.response?.data?.error || 'Rate failed');
    }
  };

  return (
    <Card
      title={`ACH diagnosticity${matrix ? ` (${matrix.diagnosticity?.length || 0} rated)` : ''}`}
      description="Split evidence ranks high — collect to discriminate."
      action={<Button onClick={load} className="h-7 text-xs">Load</Button>}
    >
      {msg && <div className="text-xs text-tactical-danger mb-2">{msg}</div>}
      {matrix ? (
        <>
          <div className="max-h-40 overflow-y-auto flex flex-col mb-3 border border-tactical-border rounded">
            {(matrix.diagnosticity || []).slice(0, 15).map((d) => (
              <div key={d.evidenceId} className="flex items-center gap-2 px-2 py-1.5 border-b border-tactical-border text-[13px]">
                <span className="text-tactical-text font-mono text-[11px]">{String(d.evidenceId).slice(0, 8)}</span>
                <span className="text-tactical-muted">{(d.ratings || []).join(' / ')}</span>
                <span className={d.diagnosticity > 0.4 ? 'text-tactical-text font-semibold' : 'text-tactical-muted'}>
                  Δ {Number(d.diagnosticity).toFixed(2)}
                </span>
                <button
                  onClick={() => { try { navigator.clipboard?.writeText(d.evidenceId); } catch { /* best-effort */ } }}
                  className="ml-auto text-[11px] text-tactical-muted hover:text-tactical-text"
                  title="Copy full evidence id"
                >
                  Copy
                </button>
              </div>
            ))}
            {(matrix.diagnosticity || []).length === 0 && (
              <div className="p-2"><EmptyState>No ACH ratings yet — rate cells below.</EmptyState></div>
            )}
          </div>
          <div className="flex flex-wrap gap-2 items-center">
            <select
              value={form.hypothesisId}
              onChange={(e) => setForm({ ...form, hypothesisId: e.target.value })}
              className={`${inputCls} w-48`}
              aria-label="Hypothesis"
            >
              <option value="">— hypothesis —</option>
              {(hyps || []).map((h) => (
                <option key={h.id} value={h.id}>{String(h.statement).slice(0, 40)} [{h.status}]</option>
              ))}
            </select>
            <input
              value={form.evidenceId}
              onChange={(e) => setForm({ ...form, evidenceId: e.target.value })}
              placeholder="Evidence id"
              aria-label="Evidence id"
              className={`${inputCls} w-56`}
            />
            <select
              value={form.rating}
              onChange={(e) => setForm({ ...form, rating: e.target.value })}
              className={`${inputCls} w-auto`}
              aria-label="ACH rating"
              title="CC strongly consistent … II strongly inconsistent"
            >
              {RATINGS.map((r) => <option key={r} value={r}>{r}</option>)}
            </select>
            <input
              value={form.rationale}
              onChange={(e) => setForm({ ...form, rationale: e.target.value })}
              placeholder="Rationale (optional)"
              className={`${inputCls} flex-1`}
            />
            <Button variant="primary" onClick={submit}>Rate</Button>
          </div>
          <p className="text-[11px] text-tactical-muted mt-1">
            CC/C consistent · N neutral · I/II inconsistent.
          </p>
        </>
      ) : (
        <EmptyState>Load to rank evidence by diagnosticity (needs 021 migration).</EmptyState>
      )}
    </Card>
  );
}
