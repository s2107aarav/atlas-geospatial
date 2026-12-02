import { useState } from 'react';
import { apiFetch as fetch } from '../http';
import { Card } from './ui';

// Job history: timings per stage, replay links, evidence-pack export.
export default function MissionBlotter({ jobs, apiBase }) {
  const [exportError, setExportError] = useState(null);
  const exportPack = async (taskId) => {
    setExportError(null);
    try {
      const r = await fetch(`${apiBase}/mission/${encodeURIComponent(taskId)}/pack`);
      if (!r.ok) throw new Error(`Evidence export failed (HTTP ${r.status}).`);
      const j = await r.json();
      const blob = new Blob([JSON.stringify(j, null, 2)], { type: 'application/json' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = `evidence-${taskId}.json`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    } catch (error) { setExportError(error.message || 'Could not export evidence pack.'); }
  };

  if (!jobs || jobs.length === 0) return null;
  return (
    <Card title="Job history" description="Stage timings, replay links, evidence-pack export.">
      {exportError && <p role="alert" className="text-xs text-tactical-danger mb-2">{exportError}</p>}
      <div className="overflow-x-auto">
        <table className="w-full text-left text-[13px]">
          <thead>
            <tr className="text-tactical-muted border-b border-tactical-border">
              <th scope="col" className="py-1 pr-3 font-medium">Task</th>
              <th scope="col" className="py-1 pr-3 font-medium">Status</th>
              <th scope="col" className="py-1 pr-3 font-medium text-right">Hits</th>
              <th scope="col" className="py-1 pr-3 font-medium text-right">Prep / infer / db (ms)</th>
              <th scope="col" className="py-1 font-medium">Actions</th>
            </tr>
          </thead>
          <tbody>
            {jobs.slice(0, 20).map(j => {
              const m = j.queryStats?.taskMetrics || j.queryStats || {};
              const prep = m.prepMs ?? m.embeddingTimeMs ?? '—';
              const infer = m.inferMs ?? '—';
              const db = m.dbSearchTimeMs ?? m.pubMs ?? '—';
              return (
                <tr key={j.id} className="border-b border-tactical-border">
                  <td className="py-1.5 pr-3 text-tactical-text font-mono text-xs">{String(j.taskId).slice(0, 8)} · {j.filename || 'replay'}</td>
                  <td className="py-1.5 pr-3 text-tactical-text">{j.status}</td>
                  <td className="py-1.5 pr-3 text-right text-tactical-text">{(j.results || []).length}</td>
                  <td className="py-1.5 pr-3 text-right text-tactical-muted">{prep}/{infer}/{db}</td>
                  <td className="py-1.5 flex gap-2">
                    <button onClick={() => {
                      try {
                        const url = new URL(window.location.href);
                        url.searchParams.set('mission', j.taskId);
                        window.history.replaceState(null, '', url.toString());
                        navigator.clipboard?.writeText(url.toString()).catch(() => { /* ignore — clipboard is best-effort */ });
                      } catch { /* ignore — replay-URL sync is best-effort */ }
                    }} className="text-xs text-tactical-muted hover:text-tactical-text underline underline-offset-2">Copy replay link</button>
                    <button onClick={() => exportPack(j.taskId)} className="text-xs text-tactical-accent hover:opacity-80 underline underline-offset-2">Evidence pack</button>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </Card>
  );
}
