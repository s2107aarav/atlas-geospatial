import { useState } from 'react';
import { apiClient as axios } from '../http';
import { fetchPack } from '../api';
import { Button, Card, EmptyState } from './ui';

const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

function downloadJson(data, filename) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}

/** Verifiable Evidence Pack v1: REAL-only, Merkle root, honesty manifest. */
export default function PackPanel({ invId }) {
  const [pack, setPack] = useState(null);
  const [msg, setMsg] = useState(null);
  const [copied, setCopied] = useState(false);
  const [replay, setReplay] = useState(null);

  const load = async () => {
    if (!invId) return;
    setMsg(null);
    setCopied(false);
    try {
      setPack(await fetchPack(invId));
    } catch (err) {
      setMsg(err.response?.data?.error || 'Pack failed — backend may predate VEP');
    }
  };

  const copyRoot = async () => {
    if (!pack?.merkleRoot) return;
    try {
      await navigator.clipboard.writeText(pack.merkleRoot);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch { /* clipboard best-effort */ }
  };

  return (
    <Card
      title={`Verifiable pack${pack ? ` (vep/1 · ${pack.leafCount} real leaves)` : ''}`}
      description="REAL-only Merkle export a third party can recompute."
      action={<Button onClick={load} className="h-7 text-xs">Build pack</Button>}
    >
      {msg && <div className="text-xs text-tactical-danger mb-2">{msg}</div>}
      {pack ? (
        <div className="text-xs flex flex-col gap-2">
          <div className="flex flex-wrap items-center gap-2 rounded px-2 py-1.5 border border-tactical-border">
            <span className="text-tactical-muted">merkle</span>
            <code className="text-tactical-text break-all flex-1 font-mono text-[11px]">{pack.merkleRoot}</code>
            <Button onClick={copyRoot} className="h-7 text-xs">
              {copied ? 'Copied' : 'Copy'}
            </Button>
          </div>
          <p className="text-tactical-muted text-[11px]">
            REAL {pack.leafCount} · excluded SYNTHETIC {pack.excludedSynthetic} · excluded UNVERIFIED {pack.excludedUnverified}
            {' '}· {pack.verify?.scope}
          </p>
          <div className="max-h-32 overflow-y-auto flex flex-col border border-tactical-border rounded">
            {(pack.realEvidence || []).slice(0, 30).map((e) => (
              <div key={e.id} className="text-tactical-text px-2 py-1 border-b border-tactical-border">
                • {String(e.id).slice(0, 8)} {e.source_type}
                <span className="text-tactical-muted"> chain {String(e.chain_hash).slice(0, 10)}</span>
              </div>
            ))}
            {(pack.realEvidence || []).length === 0 && (
              <div className="p-2"><EmptyState>No REAL evidence — promote UNVERIFIED rows before packing.</EmptyState></div>
            )}
          </div>
          <p className="text-tactical-muted">{pack.verify?.limit}</p>
          <Button onClick={() => downloadJson(pack, `vep-${invId}.json`)} className="h-7 self-start text-xs">
            Download evidence pack
          </Button>
          <details className="text-[11px] text-tactical-muted">
            <summary className="cursor-pointer hover:text-tactical-text">
              replay bundle (replay/2 — case export and verification)
            </summary>
            <div className="mt-1 flex flex-wrap gap-2 items-center">
              <Button onClick={async () => {
                try {
                  const r = await axios.get(`${API_BASE}/investigations/${invId}/replay/export`);
                  downloadJson(r.data, `replay-${invId}.json`);
                  setReplay({ note: `Exported ${(r.data.bundleHash || '').slice(0, 16)}…` });
                } catch { setMsg('Replay export failed'); }
              }} className="h-7 text-xs">Export replay</Button>
              <label className="cursor-pointer underline">
                Verify file…
                <input type="file" accept="application/json" className="hidden" onChange={async (e) => {
                  const f = e.target.files[0];
                  if (!f) return;
                  try {
                    const bundle = JSON.parse(await f.text());
                    const r = await axios.post(`${API_BASE}/replay/verify`, bundle);
                    setReplay({ valid: r.data.valid, problems: r.data.problems });
                  } catch { setMsg('Replay verify failed'); }
                }} />
              </label>
            </div>
            {replay && (
              <div className="mt-1">
                {replay.valid !== undefined && (
                  <div>{replay.valid ? 'VALID bundle' : `INVALID: ${(replay.problems || []).map(p => p.detail).join('; ')}`}</div>
                )}
                {replay.note && <div>{replay.note}</div>}
              </div>
            )}
          </details>
        </div>
      ) : (
        <EmptyState>Build to get a REAL-only pack with Merkle root a third party can recompute.</EmptyState>
      )}
    </Card>
  );
}
