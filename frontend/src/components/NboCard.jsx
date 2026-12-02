import { useState } from 'react';
import { fetchNbo } from '../api';
import { Badge, Button, Card, EmptyState } from './ui';

const KIND_TONE = {
  BLIND: 'red',
  DISCRIMINATE: 'amber',
  ADJUDICATE: 'amber',
  FILL_GAP: 'blue',
  TEST: 'gray',
  VERIFY: 'green',
};

/** Next-best-observation: ranked lawful collection priorities, deterministic. */
export default function NboCard({ invId }) {
  const [data, setData] = useState(null);
  const [msg, setMsg] = useState(null);

  const load = async () => {
    if (!invId) return;
    setMsg(null);
    try {
      setData(await fetchNbo(invId));
    } catch (err) {
      setMsg(err.response?.data?.error || 'NBO failed — backend may predate nbo/1');
    }
  };

  return (
    <Card
      title={`Next best observation${data ? ` (${data.methodVersion})` : ''}`}
      description="Ranked lawful collection priorities, deterministic."
      action={<Button onClick={load} className="h-7 text-xs">Rank</Button>}
    >
      {msg && <div className="text-xs text-tactical-danger mb-2">{msg}</div>}
      {data ? (
        <>
          <div className="flex flex-col max-h-64 overflow-y-auto border border-tactical-border rounded">
            {(data.proposals || []).slice(0, 10).map((p) => (
              <div key={`${p.kind}-${p.rank}`} className="px-2 py-1.5 border-b border-tactical-border">
                <div className="text-[13px] text-tactical-text">
                  <span className="text-tactical-muted">#{p.rank}</span>{' '}
                  <Badge tone={KIND_TONE[p.kind] || 'gray'}>{p.kind}</Badge>{' '}
                  {p.title}
                </div>
                <div className="text-xs text-tactical-muted mt-0.5">{p.rationale}</div>
                <div className="text-[11px] text-tactical-muted mt-0.5">
                  gain {Number(p.expectedGain).toFixed(2)} · cost {p.cost} · via {p.lawfulSource}
                </div>
              </div>
            ))}
            {(data.proposals || []).length === 0 && (
              <div className="p-2"><EmptyState>Nothing ranked — add hypotheses, evidence, or gaps.</EmptyState></div>
            )}
          </div>
          <p className="text-[11px] text-tactical-muted mt-1">{data.gainNote}</p>
        </>
      ) : (
        <EmptyState>Rank what to collect next: discriminators first, then contested, gaps, untested, verify backlog.</EmptyState>
      )}
    </Card>
  );
}
