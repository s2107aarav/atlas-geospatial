import { useCallback, useEffect, useRef, useState } from 'react';
import { apiClient as axios } from '../http';
import AchPanel from './AchPanel';
import PackPanel from './PackPanel';
import NboCard from './NboCard';
import PlanCard from './PlanCard';
import AnalysisOverlays from './AnalysisOverlays';
import { Badge, Button, Card, EmptyState, inputCls } from './ui';
import { promoteEvidence, createRedTeam } from '../api';
import { loadWorkspacePanes } from '../utils/workspaceLoad';

// investigation workspace — hypotheses kanban, evidence tray, gaps ribbon.
// Assessment drafting arrives with the grounded LLM layer; this workspace links and flags.
const STATUSES = ['OPEN', 'SUPPORTED', 'CONTRADICTED', 'INSUFFICIENT_EVIDENCE'];

export default function InvestigationWorkspace({ apiBase }) {
  const [invs, setInvs] = useState([]);
  const [invId, setInvId] = useState(() => new URLSearchParams(window.location.search).get('investigation'));
  const [loadingCase, setLoadingCase] = useState(Boolean(invId));
  const [hyps, setHyps] = useState([]);
  const [detail, setDetail] = useState(null);
  const [gaps, setGaps] = useState([]);
  const [suggest, setSuggest] = useState([]);
  const [evidence, setEvidence] = useState([]);
  const [events, setEvents] = useState([]);
  const [form, setForm] = useState({ statement: '' });
  const [link, setLink] = useState({ evidenceId: '', stance: 'SUPPORTS', note: '', strength: 'MODERATE' });
  const [gapForm, setGapForm] = useState({ description: '' });
  const [msg, setMsg] = useState(null);
  const [addKind, setAddKind] = useState('document');
  const [addText, setAddText] = useState('');
  const [addUrl, setAddUrl] = useState('');
  const [copilot, setCopilot] = useState(null);
  const [grounding, setGrounding] = useState(null);
  const [modelStatus, setModelStatus] = useState(null);
  const [reqs, setReqs] = useState([]);
  const [metrics, setMetrics] = useState(null);
  const [graph, setGraph] = useState({ nodes: [], edges: [] });
  const [edgeDetail, setEdgeDetail] = useState(null);
  const [pathQ, setPathQ] = useState({ from: '', to: '' });
  const [pathOut, setPathOut] = useState(null);
  const [contras, setContras] = useState([]);
  const [provFor, setProvFor] = useState(null);
  const [stacMeta, setStacMeta] = useState(null);
  const [relLedger, setRelLedger] = useState(null);
  const [gradeForm, setGradeForm] = useState({ name: '', grade: '', analyst: '', reason: '' });

  const loadContras = async () => {
    if (!invId) return;
    try {
      const r = await axios.get(`${apiBase}/investigations/${invId}/contradictions`);
      if (selectedInvestigation.current === invId) setContras(r.data.findings || []);
    } catch { if (selectedInvestigation.current === invId) setMsg('Contradiction analysis failed. Try again.'); }
  };

  const loadReliability = async () => {
    if (!invId) return;
    try {
      const r = await axios.get(`${apiBase}/investigations/${invId}/reliability`);
      if (selectedInvestigation.current === invId) setRelLedger(r.data);
    } catch { if (selectedInvestigation.current === invId) setMsg('Reliability ledger failed. Try again.'); }
  };
  const [rubric, setRubric] = useState(null);
  const [relations, setRelations] = useState({ relations: [], excluded: [] });
  const [signoff, setSignoff] = useState(null);
  const [circ, setCirc] = useState({ pairs: [] });
  const [sources, setSources] = useState([]);
  const [showSources, setShowSources] = useState(false);
  const [tri, setTri] = useState({ a: '', b: '' });
  const [triOut, setTriOut] = useState(null);
  const [journal, setJournal] = useState(null);
  const [coll, setColl] = useState({ q: '', lat: '', lon: '', from: '', to: '' });
   const [stac, setStac] = useState(() => {
     // CDSE STAC requires a datetime range: default to the trailing 30 days so
     // Search works with just a bbox instead of failing loudly on empty fields.
     const to = new Date();
     const from = new Date(to.getTime() - 30 * 864e5);
     return { bbox: '', from: from.toISOString(), to: to.toISOString(), cloud: '20', rows: null, note: null };
   });
  const [ach, setAch] = useState(null);
  const [promote, setPromote] = useState({ evidenceId: '', reviewer: '', justification: '' });
  const [redTeam, setRedTeam] = useState({ statement: '' });
  const [signForm, setSignForm] = useState({ analyst: '', decision: 'APPROVE', overrideReason: '' });
  const [signoffs, setSignoffs] = useState([]);

  const loadedCase = useRef(null);
  const requestVersion = useRef(0);
  const selectedInvestigation = useRef(invId);
  const [showCreate, setShowCreate] = useState(false);
  const [newCase, setNewCase] = useState({ title: '', question: '' });
  const [creating, setCreating] = useState(false);

  useEffect(() => {
    selectedInvestigation.current = invId;
    return () => { selectedInvestigation.current = null; };
  }, [invId]);

  const loadAll = useCallback(async (id) => {
    if (!id || selectedInvestigation.current !== id) return;
    const version = ++requestVersion.current;
    const panes = [
      ['hypotheses', `${apiBase}/investigations/${id}/hypotheses`, setHyps, [], d => d || []],
      ['gaps', `${apiBase}/investigations/${id}/gaps?suggest=true`, value => { setGaps(value.gaps); setSuggest(value.suggestions); }, { gaps: [], suggestions: [] }, d => ({ gaps: d.gaps || (Array.isArray(d) ? d : []), suggestions: d.suggestions || [] })],
      ['evidence', `${apiBase}/evidence/recent?investigationId=${encodeURIComponent(id)}`, setEvidence, [], d => d || []],
      ['timeline', `${apiBase}/investigations/${id}/timeline`, setEvents, [], d => d || []],
      ['requirements', `${apiBase}/investigations/${id}/requirements`, setReqs, [], d => d || []],
      ['metrics', `${apiBase}/investigations/${id}/metrics`, setMetrics, null, d => d],
      ['graph', `${apiBase}/investigations/${id}/graph`, setGraph, { nodes: [], edges: [] }, d => d],
      ['rubric', `${apiBase}/investigations/${id}/metrics/rubric`, setRubric, null, d => d],
      ['relations', `${apiBase}/investigations/${id}/relations`, setRelations, { relations: [], excluded: [] }, d => d],
      ['review checklist', `${apiBase}/investigations/${id}/signoff-checklist`, setSignoff, null, d => d],
      ['signoffs', `${apiBase}/investigations/${id}/signoffs`, setSignoffs, [], d => d || []],
      ['circularity', `${apiBase}/investigations/${id}/circularity`, setCirc, { pairs: [] }, d => d],
      ['contradictions', `${apiBase}/investigations/${id}/contradictions`, setContras, [], d => d.findings || []],
      ['reliability', `${apiBase}/investigations/${id}/reliability`, setRelLedger, null, d => d],
    ];
    const results = await loadWorkspacePanes(panes.map(([name, url, , fallback, unpack]) => ({
      name, load: () => axios.get(url), fallback, unpack: response => unpack(response.data),
    })), () => version === requestVersion.current && selectedInvestigation.current === id);
    if (!results) return;
    if (loadedCase.current !== id) {
      setCopilot(null);
      setGrounding(null);
      setModelStatus(null);
      setAch(null);
      setJournal(null);
      setTriOut(null);
      loadedCase.current = id;
    }
    setLoadingCase(false);
    const unavailable = [];
    results.forEach((result, index) => {
      const [name, , setter] = panes[index];
      setter(result.value);
      if (!result.available) unavailable.push(name);
    });
    setMsg(unavailable.length ? `Could not load ${unavailable.join(', ')}. Available sections remain usable.` : null);
    setDetail(null);
    setEdgeDetail(null);
    setProvFor(null);
    setStacMeta(null);
    setPathOut(null);
    setPathQ({ from: '', to: '' });
  }, [apiBase]);

  useEffect(() => {
    let active = true;
    const load = async () => {
      const [cases, registry] = await Promise.allSettled([
        axios.get(`${apiBase}/investigations`), axios.get(`${apiBase}/sources`),
      ]);
      if (!active) return;
      if (cases.status === 'fulfilled') setInvs(cases.value.data || []);
      else setMsg('Could not load investigations. Check the service connection and try again.');
      if (registry.status === 'fulfilled') setSources(registry.value.data || []);
    };
    load();
    return () => { active = false; };
  }, [apiBase]);

  useEffect(() => {
    const load = async () => { await loadAll(invId); };
    try {
      const url = new URL(window.location.href);
      if (invId) url.searchParams.set('investigation', invId);
      else url.searchParams.delete('investigation');
      window.history.replaceState(null, '', url.toString());
    } catch { /* URL sync is best-effort. */ }
    load();
    return () => { requestVersion.current += 1; };
  }, [invId, loadAll]);

  const createInvestigation = async (event) => {
    event.preventDefault();
    if (creating || !newCase.title.trim() || !newCase.question.trim()) return;
    setCreating(true);
    setMsg(null);
    try {
      const payload = { title: newCase.title.trim(), question: newCase.question.trim() };
      const response = await axios.post(`${apiBase}/investigations`, payload);
      if (!response.data?.id) throw new Error('The service did not return an investigation ID.');
      setInvs(previous => [{ ...payload, id: response.data.id, status: 'OPEN' }, ...previous]);
      setLoadingCase(true);
      setInvId(response.data.id);
      setNewCase({ title: '', question: '' });
      setShowCreate(false);
    } catch (error) {
      setMsg(error.response?.data?.error || error.message || 'Could not create investigation.');
    } finally { setCreating(false); }
  };

  const openHyp = async (hid) => {
    try { const r = await axios.get(`${apiBase}/hypotheses/${hid}`); if (selectedInvestigation.current === invId) setDetail(r.data); }
    catch { if (selectedInvestigation.current === invId) setMsg('Detail load failed'); }
  };
  const createHyp = async () => {
    if (!invId || !form.statement.trim()) return;
    try {
      await axios.post(`${apiBase}/investigations/${invId}/hypotheses`, { statement: form.statement });
      setForm({ statement: '' }); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Create failed'); }
  };
  const createRed = async () => {
    if (!invId || !redTeam.statement.trim()) return;
    try {
      await createRedTeam(invId, { statement: redTeam.statement });
      setRedTeam({ statement: '' }); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Red-team create failed — backend may predate 021'); }
  };
  const doPromote = async () => {
    if (!promote.evidenceId.trim() || promote.justification.trim().length < 10) {
      setMsg('Promote needs evidence id + justification ≥ 10 chars');
      return;
    }
    try {
      await promoteEvidence(promote.evidenceId.trim(), {
        reviewer: promote.reviewer.trim() || 'analyst',
        justification: promote.justification.trim(),
      });
      setPromote({ evidenceId: '', reviewer: '', justification: '' });
      loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Promote failed'); }
  };
  const linkEv = async () => {
    if (!detail || !link.evidenceId.trim()) return;
    try {
      await axios.post(`${apiBase}/hypotheses/${detail.id}/evidence`, { ...link });
      setLink({ evidenceId: '', stance: 'SUPPORTS', note: '', strength: 'MODERATE' });
      openHyp(detail.id); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Link failed'); }
  };
  const setStatus = async (status) => {
    if (!detail) return;
    try {
      await axios.post(`${apiBase}/hypotheses/${detail.id}/status`, { status });
      openHyp(detail.id); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Status failed'); }
  };
  const addGap = async (desc) => {
    if (!invId || !desc.trim()) return;
    try {
      await axios.post(`${apiBase}/investigations/${invId}/gaps`, { description: desc });
      setGapForm({ description: '' }); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Gap failed'); }
  };
  const loadAch = async () => {
    if (!invId || hyps.length === 0) return;
    try {
      const ds = await Promise.all(hyps.map(h => axios.get(`${apiBase}/hypotheses/${h.id}`)));
      if (selectedInvestigation.current !== invId) return;
      const cols = [];
      const seen = new Set();
      ds.forEach(r => ['supports', 'contradicts', 'neutral'].forEach(k =>
        (r.data[k] || []).forEach(it => { if (!seen.has(it.evidenceId)) { seen.add(it.evidenceId); cols.push(it); } })));
      setAch({ rows: ds.map(r => r.data), cols: cols.slice(0, 12), truncated: cols.length > 12 });
    } catch { if (selectedInvestigation.current === invId) setMsg('ACH load failed'); }
  };
  const doSignoff = async () => {
    if (!invId) return;
    try {
      await axios.post(`${apiBase}/investigations/${invId}/signoff`, { ...signForm });
      loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Sign-off failed'); }
  };
  const addEvidence = async (file) => {
    if (!invId) { setMsg('Select an investigation first'); return; }
    try {
      if (file) {
        const fd = new FormData();
        fd.append('file', file);
        fd.append('investigationId', invId);
        await axios.post(`${apiBase}/intake/structured`, fd);
      } else if (addKind === 'observation') {
        await axios.post(`${apiBase}/intake/observation`, { investigationId: invId, text: addText });
      } else {
        await axios.post(`${apiBase}/intake/document`, { investigationId: invId, text: addText || undefined, sourceUrl: addUrl || undefined });
      }
      setAddText(''); setAddUrl(''); loadAll(invId);
    } catch (err) { setMsg(err.response?.data?.error || 'Intake failed'); }
  };
  const askCopilot = async (action, body) => {
    if (!invId) { setMsg('Select an investigation first'); return; }
    try {
      const r = await axios.post(`${apiBase}/investigations/${invId}/copilot/${action}`, body || {});
      if (selectedInvestigation.current !== invId) return;
      setCopilot({ action, data: r.data });
      try {
        const ms = await axios.get(`${apiBase}/investigations/${invId}/copilot/model-status`);
        if (selectedInvestigation.current !== invId) return;
        setModelStatus(ms.data);
      } catch { /* ignore — model status is auxiliary telemetry */ }
      try {
        const gm = await axios.get(`${apiBase}/investigations/${invId}/copilot/grounding`);
        if (selectedInvestigation.current === invId) setGrounding(gm.data);
      } catch { /* ignore — grounding metrics are auxiliary telemetry */ }
    } catch (err) { if (selectedInvestigation.current === invId) setMsg(err.response?.data?.error || 'Copilot failed'); }
  };

  return (
    <div className="w-full max-w-7xl mx-auto flex flex-col gap-4 pb-12">
      <div className="flex flex-wrap gap-2 items-center bg-tactical-panel p-3 rounded border border-tactical-border">
        <span className="text-xs font-semibold text-tactical-text">Investigation</span>
        <select value={invId || ''} onChange={(e) => { setLoadingCase(Boolean(e.target.value)); setInvId(e.target.value || null); }}
          className={`${inputCls} flex-1 min-w-40`} aria-label="Select investigation">
          <option value="">— select —</option>
          {invs.map(i => <option key={i.id} value={i.id}>{i.title}</option>)}
        </select>
        <Button variant="primary" onClick={() => setShowCreate(value => !value)}>New investigation</Button>
        <Button onClick={() => setShowSources(!showSources)}>
          Sources ({sources.length}) {showSources ? '▾' : '▸'}
        </Button>
      </div>
      {showCreate && (
        <Card title="Start an investigation" description="Define the question your evidence needs to answer.">
          <form onSubmit={createInvestigation} className="flex flex-col gap-3">
            <label className="text-xs text-tactical-text">Investigation title
              <input required maxLength={200} value={newCase.title} onChange={event => setNewCase({ ...newCase, title: event.target.value })} className={`${inputCls} mt-1`} placeholder="e.g. Wetland land-use review" />
            </label>
            <label className="text-xs text-tactical-text">Intelligence question
              <textarea required maxLength={4000} value={newCase.question} onChange={event => setNewCase({ ...newCase, question: event.target.value })} className={`${inputCls} mt-1 min-h-20 py-2`} placeholder="What do you need to establish?" />
            </label>
            <div className="flex gap-2">
              <Button type="submit" variant="primary" disabled={creating || !newCase.title.trim() || !newCase.question.trim()}>{creating ? 'Creating…' : 'Create investigation'}</Button>
              <Button type="button" disabled={creating} onClick={() => setShowCreate(false)}>Cancel</Button>
            </div>
          </form>
        </Card>
      )}
      {showSources && (
        <div className="bg-tactical-panel border border-tactical-border rounded p-3 text-xs max-h-48 overflow-y-auto">
          <p className="text-tactical-muted mb-1">Source registry — license, access, reliability (analyst-editable notes via API)</p>
          {sources.map(s => (
            <div key={s.name} className="py-1 border-b border-tactical-border">
              <span className="text-tactical-text font-semibold">{s.name}</span>
              <span className="text-tactical-muted"> [{s.type}] {s.license || ''}</span>
              {s.reliability && <Badge tone={s.reliability <= 'B' ? 'green' : s.reliability === 'C' ? 'amber' : 'red'}>grade {s.reliability}</Badge>}
              <div className="text-tactical-muted">{s.reliabilityNote || ''}{s.reliabilityReason ? ` — graded by ${s.reliabilitySetBy}: ${s.reliabilityReason}` : ''}</div>
            </div>
          ))}
        </div>
      )}
      {msg && <div role="alert" className="text-xs text-tactical-danger bg-tactical-panel border border-tactical-danger/50 rounded p-2">{msg}</div>}
      {!invId && <div className="text-xs text-tactical-muted">Select an investigation or create one to begin collecting and reviewing evidence.</div>}

      {invId && loadingCase && <p role="status" className="text-sm text-tactical-muted">Loading investigation…</p>}
      {invId && !loadingCase && (<>
        {/* Requirements checklist + live metrics */}
        <Card
          title={`Requirements (${reqs.filter(r => r.status !== 'OPEN').length}/${reqs.length} advanced)`}
          description={metrics ? (
            `Evidence ${metrics.evidenceTotal} · hypotheses ${metrics.hypothesesTotal} `
            + `(${metrics.hypothesesContradicted} contradicted) · gaps open ${metrics.gapsOpen} · `
            + `requirements open ${metrics.requirementsOpen} · quarantine ${metrics.quarantineViolations} · `
            + `auto-resolved ${metrics.autoResolvedHypotheses}`
          ) : undefined}
        >
          <div className="grid grid-cols-1 md:grid-cols-2 gap-1">
            {reqs.map(r => (
              <div key={r.id} className="flex items-center gap-2 rounded px-2 py-1 border border-tactical-border">
                <span className="font-semibold text-[13px] text-tactical-text">{r.code}</span>
                <span className="text-tactical-muted text-[13px] flex-1">{r.question}</span>
                <select value={r.status}
                  onChange={async (e) => {
                    try {
                      await axios.post(`${apiBase}/investigations/requirements/${r.id}/status`, { status: e.target.value });
                      loadAll(invId);
                    } catch (err) { setMsg(err.response?.data?.error || 'Status failed'); }
                  }}
                  aria-label={`Status for ${r.code}`}
                  className="bg-tactical-panel border border-tactical-border rounded text-xs px-1 py-0.5">
                  {['OPEN', 'PARTIAL', 'ANSWERED', 'CONTRADICTED'].map(s => <option key={s} value={s}>{s}</option>)}
                </select>
              </div>
            ))}
          </div>
        </Card>

        {/* Gaps */}
        <Card title={`Collection gaps (${gaps.filter(g => g.status === 'OPEN').length} open)`}>
          <div className="flex flex-col gap-1 text-[13px]">
            {gaps.map(g => <div key={g.id} className="text-tactical-text">• {g.description} <span className="text-tactical-muted">[{g.status}]</span></div>)}
            {suggest.map((s, i) => (
              <div key={i} className="text-tactical-text">○ suggested [{s.kind}]: {s.description}
                <Button onClick={() => addGap(`${s.kind}: ${s.description}`)} className="ml-2 h-7 text-xs">Adopt</Button>
              </div>
            ))}
          </div>
          <div className="flex gap-2 mt-2">
            <input value={gapForm.description} onChange={(e) => setGapForm({ description: e.target.value })}
              placeholder="New gap: what evidence is missing?" className={`${inputCls} flex-1`} />
            <Button onClick={() => addGap(gapForm.description)}>Add gap</Button>
          </div>
        </Card>

        {/* Temporal contradictions: computed, always OPEN, never auto-resolved */}
        <Card
          title={`Temporal contradictions (${contras.length})`}
          description="Coverage gaps, impossible co-locations, report inversions, split candidates. Fix the data — findings vanish when it agrees."
          action={<Button onClick={loadContras} className="h-7 text-xs">Recompute</Button>}
        >
          <div className="flex flex-col gap-2 text-xs">
            {contras.map(f => (
              <div key={f.id} className="text-tactical-text bg-tactical-dark border border-tactical-border rounded p-2">
                <div><Badge tone="red">{f.type}</Badge> <span className="text-tactical-muted">[{f.status}]</span></div>
                <div className="mt-1">{f.explanation}</div>
                <div className="text-tactical-muted mt-1">
                  {(f.subjects || []).map((s, i) => <span key={i}>{i > 0 ? ' · ' : ''}{s.kind}: {s.label}</span>)}
                </div>
                {f.inputs && <pre className="mt-1 overflow-x-auto text-[11px]">{JSON.stringify(f.inputs, null, 1)}</pre>}
              </div>
            ))}
            {contras.length === 0 && <EmptyState>No temporal contradictions — intervals, coverage, and chronology agree.</EmptyState>}
          </div>
        </Card>

        {/* Source reliability: grades + live track records + ceilings (no probabilities) */}
        <Card
          title={`Source reliability${relLedger ? ` — case ceiling ${relLedger.caseCeiling}-capable` : ''}`}
          description="Admiralty-style grades (analyst-set) + per-case corroboration history. Ceilings cap words, not numbers."
          action={<Button onClick={loadReliability} className="h-7 text-xs">Load ledger</Button>}
        >
          {relLedger ? (
            <div className="flex flex-col gap-1 text-xs">
              {(relLedger.publishers || []).map(p => (
                <div key={p.publisher} className="text-tactical-text">
                  <span className="font-semibold">{p.publisher}</span>{' '}
                  <Badge tone={!p.grade || p.grade > 'C' ? 'amber' : 'green'}>{p.grade ? `grade ${p.grade}` : 'ungraded'}</Badge>{' '}
                  <Badge tone={p.ceiling === 'HIGH' ? 'green' : p.ceiling === 'MODERATE' ? 'amber' : 'red'}>{p.ceiling}-capable</Badge>{' '}
                  <span className="text-tactical-muted">used {p.used} · corroborated {p.corroborated} · contradicted {p.contradicted}</span>
                  <div className="text-tactical-muted text-[11px]">{(p.reasons || []).join(' · ')}</div>
                </div>
              ))}
              {(relLedger.publishers || []).length === 0 && <EmptyState>No publishers in this case yet.</EmptyState>}
              <div className="flex flex-wrap gap-2 mt-1 items-center">
                <input value={gradeForm.name} onChange={(e) => setGradeForm({ ...gradeForm, name: e.target.value })} placeholder="Source name"
                  aria-label="Source name" className={`${inputCls} w-36`} />
                <select value={gradeForm.grade} onChange={(e) => setGradeForm({ ...gradeForm, grade: e.target.value })}
                  aria-label="Grade" className={`${inputCls} w-24`}>
                  <option value="">grade…</option>
                  {['A', 'B', 'C', 'D', 'E', 'F'].map(g => <option key={g} value={g}>{g}</option>)}
                </select>
                <input value={gradeForm.analyst} onChange={(e) => setGradeForm({ ...gradeForm, analyst: e.target.value })} placeholder="Analyst"
                  aria-label="Analyst" className={`${inputCls} w-28`} />
                <input value={gradeForm.reason} onChange={(e) => setGradeForm({ ...gradeForm, reason: e.target.value })} placeholder="Reason (≥10 chars)"
                  aria-label="Grade reason" className={`${inputCls} flex-1`} />
                <Button onClick={async () => {
                  try {
                    await axios.patch(`${apiBase}/sources/${encodeURIComponent(gradeForm.name)}/grade`, {
                      reliability: gradeForm.grade, analyst: gradeForm.analyst, reason: gradeForm.reason,
                    });
                    setMsg(`Graded ${gradeForm.name}`); setGradeForm({ name: '', grade: '', analyst: '', reason: '' });
                    loadReliability();
                  } catch (err) { setMsg(err.response?.data?.error || 'Grading failed'); }
                }}>Set grade</Button>
              </div>
            </div>
          ) : <EmptyState>Load the ledger to see grades, track records, and ceilings.</EmptyState>}
        </Card>

        {/* Hypotheses rubric + stance matrix */}
        {rubric && (          <div className="bg-tactical-panel border border-tactical-border rounded p-3 text-xs">
            <span className="font-semibold text-tactical-text">Confidence ceiling: {rubric.maxAllowed}</span>
            <span className="text-tactical-muted"> — analyst may not exceed without journaled override: </span>
            {(rubric.criteria || []).map(c => (
              <span key={c.id} className={c.met ? 'text-tactical-success' : 'text-tactical-danger'} title={c.detail}> [{c.met ? '✓' : '✗'} {c.id}]</span>
            ))}
          </div>
        )}
        <Card
          title="Stance matrix"
          description="Cells link through to evidence."
          action={<Button onClick={loadAch} className="h-7 text-xs">Load matrix</Button>}
        >
          {ach ? (
            <div className="overflow-x-auto">
              <table className="text-xs border-collapse w-full">
                <thead>
                  <tr>
                    <th scope="col" className="text-left py-1 pr-3 border-b border-tactical-border text-tactical-muted font-medium">Hypothesis \ evidence</th>
                    {ach.cols.map(c => <th scope="col" key={c.evidenceId} title={`${c.sourceType} ${c.strength}`} className="p-1 border-b border-tactical-border text-tactical-muted font-normal">{String(c.evidenceId).slice(0, 8)}</th>)}
                  </tr>
                </thead>
                <tbody>
                  {ach.rows.map(r => (
                    <tr key={r.id} className="border-b border-tactical-border">
                      <td className="py-1 pr-3 text-tactical-text max-w-[220px] truncate" title={r.statement}>{r.statement} [{r.status}]</td>
                      {ach.cols.map(c => {
                        const cell = ['supports', 'contradicts', 'neutral'].flatMap(k => (r[k] || []).map(it => ({ ...it, k }))).find(it => String(it.evidenceId) === String(c.evidenceId));
                        return (
                          <td key={c.evidenceId} className="p-1 text-center">
                            {cell ? <span title={`${cell.k} · ${cell.linkStrength || 'ungraded'}${cell.note ? ' — ' + cell.note : ''}`}
                              className={cell.k === 'supports' ? 'text-tactical-success font-semibold' : cell.k === 'contradicts' ? 'text-tactical-danger font-semibold' : 'text-tactical-muted'}>
                              {cell.k === 'supports' ? 'S' : cell.k === 'contradicts' ? 'C' : 'N'}</span>
                              : <span className="text-tactical-muted opacity-40">·</span>}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
              {ach.truncated && <div className="text-[11px] text-tactical-muted mt-1">Columns capped at 12.</div>}
            </div>
          ) : (
            <EmptyState>Load to render stance cells from stored links.</EmptyState>
          )}
        </Card>
        <AchPanel invId={invId} hyps={hyps} />
        <NboCard invId={invId} />
        <PlanCard key={invId} invId={invId} apiBase={apiBase} setMsg={setMsg} loadAll={loadAll} />
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-4 items-start">
          <div className="lg:col-span-2 flex flex-col gap-4 min-w-0">
        <Card title="Hypotheses">
          {hyps.length === 0 ? (
            <EmptyState>No hypotheses yet — add the first claim to test below.</EmptyState>
          ) : (
            <table className="w-full text-[13px]">
              <thead>
                <tr className="text-left text-[11px] text-tactical-muted border-b border-tactical-border">
                  <th scope="col" className="font-medium py-1 pr-3">Statement</th>
                  <th scope="col" className="font-medium py-1 pr-3 w-28">Status</th>
                  <th scope="col" className="font-medium py-1 w-24">Origin</th>
                </tr>
              </thead>
              <tbody>
                {hyps.map(h => (
                  <tr
                    key={h.id}
                    onClick={() => openHyp(h.id)}
                    onKeyDown={(e) => { if (e.key === 'Enter') openHyp(h.id); }}
                    tabIndex={0}
                    className="border-b border-tactical-border cursor-pointer hover:bg-black/5"
                  >
                    <td className="py-1.5 pr-3 text-tactical-text">{h.statement}</td>
                    <td className="py-1.5 pr-3">
                      <Badge tone={h.status === 'OPEN' ? 'gray' : h.status === 'SUPPORTED' ? 'green' : h.status === 'CONTRADICTED' ? 'red' : 'amber'}>
                        {h.status}
                      </Badge>
                    </td>
                    <td className="py-1.5">
                      {h.origin === 'AUTO_RED_TEAM'
                        ? <Badge tone="red" title="Training-only counter-reading; stays OPEN">Red-team</Badge>
                        : <span className="text-tactical-muted text-xs">Analyst</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <div className="flex gap-2 mt-3">
            <input value={form.statement} onChange={(e) => setForm({ statement: e.target.value })}
              placeholder="New hypothesis (analyst-owned)" className={`${inputCls} flex-1`} />
            <Button variant="primary" onClick={createHyp}>Add</Button>
          </div>
          <div className="flex gap-2 mt-2">
            <input value={redTeam.statement} onChange={(e) => setRedTeam({ statement: e.target.value })}
              placeholder="Counter-reading (training-only, stays open)" className={`${inputCls} flex-1`} />
            <Button variant="danger" onClick={createRed} title="Builds the strongest counter-hypothesis from the same evidence; cannot conclude">Red-team</Button>
          </div>
        </Card>

        {/* Detail */}
        {detail && (
          <Card title={detail.statement}>
            {detail.contradictionDetected && (
              <div className="mb-3">
                <Badge tone="red" title="Evidence sits on both sides">
                  Conflict — evidence on both sides. The system does not resolve; the analyst decides.
                </Badge>
              </div>
            )}
            <div className="text-xs text-tactical-muted">
              Status {detail.status} · {detail.independentPublishers} independent publishers{detail.origins && detail.origins.independentOrigins !== undefined ? ` (${detail.origins.independentOrigins} derivative-adjusted origins)` : ''} · strengths {(detail.strengthsPresent || []).join(', ') || 'none'}
            </div>
            <div className="grid grid-cols-1 md:grid-cols-3 gap-2 mt-3 text-[13px]">
              {[['supports', 'green'], ['contradicts', 'red'], ['neutral', 'gray']].map(([k, tone]) => (
                <div key={k} className="rounded p-2 border border-tactical-border">
                  <Badge tone={tone}>{k} ({(detail[k] || []).length})</Badge>
                  <div className="mt-1">
                  {(detail[k] || []).map(it => <div key={it.evidenceId} className="text-tactical-muted mt-1">• {it.sourceType} {it.strength} [{it.linkStrength || 'ungraded'}]{it.note ? ` — ${it.note}` : ''}</div>)}
                  </div>
                </div>
              ))}
            </div>
            <div className="flex flex-wrap gap-2 mt-3">
              <input value={link.evidenceId} onChange={(e) => setLink({ ...link, evidenceId: e.target.value })}
                placeholder="Evidence id" aria-label="Evidence id" className={`${inputCls} w-64`} />
              <select value={link.stance} onChange={(e) => setLink({ ...link, stance: e.target.value })}
                aria-label="Stance" className={`${inputCls} w-auto`}>
                <option>SUPPORTS</option><option>CONTRADICTS</option><option>NEUTRAL</option>
              </select>
              <select value={link.strength} onChange={(e) => setLink({ ...link, strength: e.target.value })}
                className={`${inputCls} w-auto`} title="Analyst strength word" aria-label="Link strength">
                <option>STRONG</option><option>MODERATE</option><option>WEAK</option>
              </select>
              <input value={link.note} onChange={(e) => setLink({ ...link, note: e.target.value })}
                placeholder="Note" className={`${inputCls} flex-1`} />
              <Button variant="primary" onClick={linkEv}>Link</Button>
            </div>
            <div className="flex gap-2 mt-2 text-xs items-center">
              <span className="text-tactical-muted">Set status:</span>
              {STATUSES.filter(s => s !== detail.status).map(s => (
                <Button key={s} onClick={() => setStatus(s)} className="h-7 text-xs">{s}</Button>
              ))}
            </div>
          </Card>
        )}
          </div>
          <div className="flex flex-col gap-4 min-w-0">
            <PackPanel invId={invId} />
            {signoff && (
              <Card
                title="Sign-off gate"
                description={signoff.pass ? 'All checks pass.' : 'Blocked — resolve checks or record an override.'}
                action={<Badge tone={signoff.pass ? 'green' : 'red'}>{signoff.pass ? 'Pass' : 'Blocked'}</Badge>}
              >
                <div className="flex flex-wrap gap-2 text-xs items-center">
                  <input value={signForm.analyst} onChange={(e) => setSignForm({ ...signForm, analyst: e.target.value })}
                    placeholder="Analyst name (required)" aria-label="Analyst name" className={`${inputCls} w-44`} />
                  <select value={signForm.decision} onChange={(e) => setSignForm({ ...signForm, decision: e.target.value })}
                    aria-label="Decision" className={`${inputCls} w-auto`}>
                    <option>APPROVE</option><option>REJECT</option>
                  </select>
                  <input value={signForm.overrideReason} onChange={(e) => setSignForm({ ...signForm, overrideReason: e.target.value })}
                    placeholder="Override reason (required if blocked + approve)" className={`${inputCls} flex-1`} />
                  <Button variant="primary" onClick={doSignoff}>Sign</Button>
                  <Button onClick={() => window.print()}>Print</Button>
                </div>
                {signoffs.length > 0 && (
                  <div className="mt-2 text-xs text-tactical-muted">
                    {signoffs.map(s => <div key={s.id}>• {s.decision} by {s.analyst} {s.overrideReason ? `(override: ${s.overrideReason})` : ''}</div>)}
                  </div>
                )}
              </Card>
            )}
          </div>
        </div>

        {/* Temporal relations */}
        <Card
          title={`Temporal relations (${relations.relations.length})`}
          description="Every edge is a stored join row."
        >
          <div className="max-h-32 overflow-y-auto text-xs flex flex-col gap-1">
            {relations.relations.slice(0, 50).map((r, i) => (
              <div key={i} className="text-tactical-text">• {r.a.title} <span className="text-tactical-accent">[{r.relation}]</span> {r.b.title}</div>
            ))}
            {relations.excluded.map((x, i) => (
              <div key={'x' + i} className="text-tactical-muted italic">○ {x.title}: {x.reason}</div>
            ))}
          </div>
          {signoff && (
            <div className="text-[11px] mt-2 flex flex-wrap gap-2">
              {signoff.checks.map(c => (
                <Badge key={c.id} tone={c.pass ? 'green' : 'red'} title={c.detail}>
                  {c.pass ? '✓' : '✗'} {c.id}
                </Badge>
              ))}
            </div>
          )}
        </Card>
        <Card
          title="Live collection"
          description="Keyless: GDELT reports, Open-Meteo context, Overpass OSM features. FIRMS needs a key (explicit unavailable without it). ADS-B/AIS: no movement-data access — honestly unwired."
        >
          <div className="flex flex-wrap gap-2 items-center">
            <input value={coll.q} onChange={(e) => setColl({ ...coll, q: e.target.value })} placeholder="GDELT query"
              aria-label="GDELT query" className={`${inputCls} w-48`} />
            <Button onClick={async () => {
              if (!invId || !coll.q.trim()) { setMsg('Pick investigation + query'); return; }
              try {
                const r = await axios.post(`${apiBase}/collect/gdelt`, { investigationId: invId, query: coll.q, timespan: '7d' });
                setMsg(`GDELT: ${r.data.collected} rows`); loadAll(invId);
              } catch (err) { setMsg(err.response?.data?.error || 'GDELT failed'); }
            }}>Pull reports</Button>
            <input value={coll.lat} onChange={(e) => setColl({ ...coll, lat: e.target.value })} placeholder="lat"
              aria-label="Latitude" className={`${inputCls} w-20`} />
            <input value={coll.lon} onChange={(e) => setColl({ ...coll, lon: e.target.value })} placeholder="lon"
              aria-label="Longitude" className={`${inputCls} w-20`} />
            <input value={coll.from} onChange={(e) => setColl({ ...coll, from: e.target.value })} placeholder="yyyy-mm-dd"
              aria-label="Start date" className={`${inputCls} w-28`} />
            <input value={coll.to} onChange={(e) => setColl({ ...coll, to: e.target.value })} placeholder="yyyy-mm-dd"
              aria-label="End date" className={`${inputCls} w-28`} />
            <Button onClick={async () => {
              if (!invId) { setMsg('Pick investigation'); return; }
              try {
                await axios.post(`${apiBase}/collect/weather`, { investigationId: invId, lat: parseFloat(coll.lat), lon: parseFloat(coll.lon), startDate: coll.from, endDate: coll.to });
                setMsg('Weather series stored'); loadAll(invId);
              } catch (err) { setMsg(err.response?.data?.error || 'Weather failed'); }
            }}>Pull weather</Button>
            <input value={coll.bbox || ''} onChange={(e) => setColl({ ...coll, bbox: e.target.value })} placeholder="bbox w,s,e,n (≤2° span)"
              aria-label="OSM bounding box" className={`${inputCls} w-44`} />
            <input value={coll.tags || ''} onChange={(e) => setColl({ ...coll, tags: e.target.value })} placeholder="tags: military,aeroway"
              aria-label="OSM tag keys" className={`${inputCls} w-44`} />
            <Button onClick={async () => {
              if (!invId || !coll.bbox) { setMsg('Pick investigation + bbox'); return; }
              try {
                const r = await axios.post(`${apiBase}/collect/overpass`, {
                  investigationId: invId, bbox: coll.bbox,
                  tags: (coll.tags || 'military').split(',').map(s => s.trim()).filter(Boolean),
                });
                setMsg(`Overpass: ${r.data.collected} OSM features (ODbL, unknown time)`); loadAll(invId);
              } catch (err) { setMsg(err.response?.data?.error || 'Overpass failed'); }
            }}>Pull OSM features</Button>
            <Button onClick={async () => {
              if (!invId || !coll.bbox) { setMsg('Pick investigation + bbox ( reused as FIRMS area )'); return; }
              try {
                const r = await axios.post(`${apiBase}/collect/firms`, {
                  investigationId: invId, area: coll.bbox, dayRange: 2,
                });
                setMsg(`FIRMS: ${r.data.collected} hotspots`); loadAll(invId);
              } catch (err) { setMsg(err.response?.data?.error || 'FIRMS failed'); }
            }}>Pull FIRMS hotspots</Button>
          </div>
        </Card>
        <Card
          title="Real imagery (Sentinel-2 · CDSE STAC)"
          description="REAL publisher scenes (ESA Copernicus) with acquisition time, footprint, cloud cover. Ledgered UNVERIFIED until promoted — never synthetic."
        >
          <div className="flex flex-wrap gap-2 items-center">
            <input value={stac.bbox} onChange={(e) => setStac({ ...stac, bbox: e.target.value })} placeholder="bbox w,s,e,n"
              aria-label="Bounding box" className={`${inputCls} w-44`} />
            <input value={stac.from} onChange={(e) => setStac({ ...stac, from: e.target.value })} placeholder="2024-06-01T00:00:00Z"
              aria-label="Datetime from" className={`${inputCls} w-44`} />
            <input value={stac.to} onChange={(e) => setStac({ ...stac, to: e.target.value })} placeholder="2024-06-10T00:00:00Z"
              aria-label="Datetime to" className={`${inputCls} w-44`} />
            <input value={stac.cloud} onChange={(e) => setStac({ ...stac, cloud: e.target.value })} placeholder="cloud ≤ %"
              aria-label="Max cloud percent" className={`${inputCls} w-24`} />
            <Button onClick={async () => {
              try {
                const r = await axios.post(`${apiBase}/stac/search`, {
                  bbox: stac.bbox,
                  datetimeFrom: stac.from || undefined,
                  datetimeTo: stac.to || undefined,
                  cloudMax: stac.cloud === '' ? undefined : parseFloat(stac.cloud),
                  limit: 10,
                });
                setStac({ ...stac, rows: r.data, note: null });
              } catch (err) { setStac({ ...stac, note: err.response?.data?.error || 'STAC search failed' }); }
            }}>Search scenes</Button>
          </div>
          {stac.note && <div className="text-xs text-tactical-muted mt-2">{stac.note}</div>}
          {stac.rows && (
            <div className="text-xs mt-2 flex flex-col gap-1">
              <div className="text-tactical-muted">
                {stac.rows.scenes.length} REAL scenes{stac.rows.filteredOut ? ` (${stac.rows.filteredOut} over cloud limit)` : ''} — thumbnails are previews; band COGs need CDSE S3 credentials (see tileable reason).
              </div>
              {stac.rows.scenes.map(s => (
                <div key={s.id || s.itemId} className="flex flex-col gap-1">
                <div className="flex flex-wrap items-center gap-2">
                  <Badge tone="green">REAL</Badge>
                  <span>{s.itemId}</span>
                  <span className="text-tactical-muted">{s.acquiredAt} · cloud {s.cloudCover}% · {s.mgrsTile} · {s.platform}</span>
                  {s.thumbnail && <a className="underline" href={s.thumbnail} target="_blank" rel="noreferrer">preview</a>}
                   <Button onClick={async () => {
                     if (stacMeta && stacMeta.id === s.id) { setStacMeta(null); return; }
                     try {
                       const d = await axios.get(`${apiBase}/stac/scenes/${s.id}`);
                       setStacMeta(d.data);
                     } catch {
                       // Search rows are transient until Acquire ledgers them, so the
                       // detail lookup 404s. Render what the summary already carries
                       // instead of failing the button.
                       setStacMeta({
                         id: s.id, collection: s.collection, itemId: s.itemId,
                         acquiredAt: s.acquiredAt, cloudCover: s.cloudCover,
                         mgrsTile: s.mgrsTile, platform: s.platform,
                         thumbnail: s.thumbnail, tileable: s.tileable,
                         tileableReason: s.tileableReason, _unledgered: true,
                       });
                     }
                   }} className="h-6 text-[11px]">Meta</Button>
                  <Button onClick={async () => {
                    if (!invId) { setMsg('Pick investigation first'); return; }
                    try {
                      const r = await axios.post(`${apiBase}/stac/acquire`, {
                        investigationId: invId, collection: s.collection, itemId: s.itemId,
                      });
                      setMsg(`Scene acquired → evidence ${r.data.evidenceId.slice(0, 8)} (UNVERIFIED tier)`);
                      loadAll(invId);
                    } catch (err) { setMsg(err.response?.data?.error || 'Acquire failed'); }
                  }}>Acquire</Button>
                </div>
                {stacMeta && stacMeta.id === s.id && (
                  <div className="text-[11px] text-tactical-muted ml-2">
                    <div>collection {stacMeta.collection} · bbox {stacMeta.bbox} · hash {(stacMeta.contentHash || '').slice(0, 16)}…</div>
                    <div>visual asset: {(stacMeta.visualAsset || '').slice(0, 80)}…</div>
                     <div>tileable: {String(stacMeta.tileable)} — {stacMeta.tileableReason}</div>
                     {stacMeta._unledgered && <div>not yet ledgered — Acquire persists full metadata + content hash.</div>}
                    <div className="flex gap-2">
                      {stacMeta.thumbnail && stacMeta.thumbnail !== 'None' && <a className="underline" href={stacMeta.thumbnail} target="_blank" rel="noreferrer">thumbnail</a>}
                      {stacMeta.product && stacMeta.product !== 'None' && <span title={stacMeta.product}>full product (auth-gated OData)</span>}
                    </div>
                  </div>
                )}
                </div>
              ))}
            </div>
          )}
        </Card>
        <Card
          title="Analysis overlays"
          description="Before/after swipe, change-mask and detection overlays, evidence basis. All client-side; provenance shown per artifact."
        >
          <AnalysisOverlays />
        </Card>
        <Card title="Change triage">
          <div className="flex flex-wrap gap-2">
            <input value={tri.a} onChange={(e) => setTri({ ...tri, a: e.target.value })} placeholder="Task A id"
              aria-label="Task A id" className={`${inputCls} w-64`} />
            <input value={tri.b} onChange={(e) => setTri({ ...tri, b: e.target.value })} placeholder="Task B id"
              aria-label="Task B id" className={`${inputCls} w-64`} />
            <Button onClick={async () => {
              try {
                const r = await axios.post(`${apiBase}/triage/delta`, { taskA: tri.a.trim(), taskB: tri.b.trim() });
                setTriOut(r.data);
              } catch (err) { setMsg(err.response?.data?.error || 'Triage failed'); }
            }}>Compare</Button>
          </div>
          {triOut && (
            <div className="text-xs text-tactical-text mt-2">
              ΔNDVI {Number(triOut.deltaNdvi).toFixed(3)} · ΔNDWI {Number(triOut.deltaNdwi).toFixed(3)} ·
              Δbright {Number(triOut.deltaBrightness).toFixed(1)} · verdict: <strong>{triOut.verdict}</strong> (baseline n={triOut.baselinePairs})
              {triOut.candidate !== undefined && (
                <span> · candidate: <strong>{triOut.candidate ? 'yes — confirm/reject as event (nothing auto-created)' : 'no'}</strong></span>
              )}
            </div>
          )}
          <div className="flex flex-wrap gap-2 mt-2">
            <Button onClick={async () => {
              try {
                const r = await axios.post(`${apiBase}/triage/propose`, { taskA: tri.a.trim(), taskB: tri.b.trim() });
                setTriOut(r.data);
              } catch (err) { setMsg(err.response?.data?.error || 'Propose failed'); }
            }}>Propose change candidate</Button>
            <Button onClick={async () => {
              if (!invId) return;
              try {
                const [j, v] = await Promise.all([
                  axios.get(`${apiBase}/investigations/${invId}/journal`),
                  axios.get(`${apiBase}/investigations/${invId}/journal/verify`),
                ]);
                setJournal({ rows: j.data, verify: v.data });
              } catch { setMsg('Journal load failed'); }
            }}>Journal + verify</Button>
          </div>
          {journal && (
            <div className="text-[11px] mt-2">
              <Badge tone={journal.verify.valid ? 'green' : 'red'}>
                Chain {journal.verify.valid ? `valid (${journal.verify.entries} entries)` : `broken at ${journal.verify.brokenAt}`}
              </Badge>
              <div className="max-h-32 overflow-y-auto mt-1 flex flex-col gap-0.5">
                {journal.rows.slice(-20).map(r => <div key={r.id} className="text-tactical-muted">{r.action} — {r.detail} <span className="text-tactical-muted">({r.actor})</span></div>)}
              </div>
            </div>
          )}
        </Card>
        <Card
          title={`Link map (${graph.nodes.length} nodes, ${graph.edges.length} edges)`}
          description="Stored edges are join rows; computed edges show their calculation. Click an edge for why."
        >
          <div className="max-h-40 overflow-y-auto text-xs flex flex-col gap-1">
            {graph.edges.slice(0, 100).map((ed, i) => {
              const label = (id) => (graph.nodes.find(n => String(n.id) === String(id)) || {}).label || String(id).slice(0, 8);
              return (
                <div key={i} className="text-tactical-text cursor-pointer hover:underline"
                  onClick={() => setEdgeDetail(ed)}
                  title={ed.explanation || ed.label}>
                  <Badge tone={ed.origin === 'computed' ? 'blue' : 'green'}>{ed.origin || 'stored'}</Badge>
                  {' '}{label(ed.from)} <span className="text-tactical-accent">—[{ed.label}]→</span> {label(ed.to)}
                </div>
              );
            })}
            {graph.edges.length === 0 && <EmptyState>No links yet — attach evidence to entities, events, or hypotheses.</EmptyState>}
            {graph.computedTruncated && <div className="text-tactical-muted text-[11px]">Computed edges capped at 200 — narrow the case to see more.</div>}
          </div>
          {edgeDetail && (
            <div className="mt-2 text-[11px] text-tactical-text bg-tactical-dark border border-tactical-border rounded p-2">
              <div><strong>Why this edge:</strong> {edgeDetail.explanation || edgeDetail.label}</div>
              {edgeDetail.inputs && <pre className="mt-1 overflow-x-auto">{JSON.stringify(edgeDetail.inputs, null, 1)}</pre>}
              <Button onClick={() => setEdgeDetail(null)} className="h-6 text-[11px] mt-1">Close</Button>
            </div>
          )}
          <div className="flex flex-wrap gap-2 mt-2 items-center">
            <select value={pathQ.from} onChange={(e) => setPathQ({ ...pathQ, from: e.target.value })}
              aria-label="Path from" className={`${inputCls} w-40`}>
              <option value="">from…</option>
              {graph.nodes.map(n => <option key={n.id} value={n.id}>{n.label}</option>)}
            </select>
            <select value={pathQ.to} onChange={(e) => setPathQ({ ...pathQ, to: e.target.value })}
              aria-label="Path to" className={`${inputCls} w-40`}>
              <option value="">to…</option>
              {graph.nodes.map(n => <option key={n.id} value={n.id}>{n.label}</option>)}
            </select>
            <Button onClick={async () => {
              if (!invId || !pathQ.from || !pathQ.to) { setMsg('Pick investigation + both ends'); return; }
              try {
                const r = await axios.get(`${apiBase}/investigations/${invId}/graph/paths`,
                  { params: { from: pathQ.from, to: pathQ.to, depth: 4 } });
                setPathOut(r.data);
              } catch { setMsg('Path search failed'); }
            }}>Find paths</Button>
          </div>
          {pathOut && (
            <div className="text-[11px] mt-2 flex flex-col gap-1">
              <div className="text-tactical-muted">{pathOut.count} path(s) — each step carries its explanation.</div>
              {pathOut.paths.slice(0, 5).map((p, i) => (
                <div key={i} className="text-tactical-text">
                  {p.map((s, j) => <span key={j}>{j > 0 ? ' → ' : ''}[{s.label}] <em>{(s.explanation || '').slice(0, 90)}</em></span>)}
                </div>
              ))}
            </div>
          )}
        </Card>

        {/* Circularity: derivative candidates from stored text vectors */}
        <Card
          title={`Circularity (${circ.pairs.length} derivative candidates ≥ ${circ.threshold || 0.94})`}
          action={<Button onClick={async () => {
            if (!invId) return;
            try {
              const r = await axios.post(`${apiBase}/investigations/${invId}/embed-texts`);
              setMsg(`Embedded ${r.data.embedded} rows, skipped ${r.data.skippedBlank}`);
              loadAll(invId);
            } catch (err) { setMsg(err.response?.data?.error || 'Embed failed — NLP service down?'); }
          }} className="h-7 text-xs">Embed missing texts</Button>}
        >
          <div className="max-h-32 overflow-y-auto text-xs flex flex-col gap-1">
            {circ.pairs.slice(0, 20).map((p, i) => (
              <div key={i} className="text-tactical-text">• {String(p.a).slice(0, 8)} ≈ {String(p.b).slice(0, 8)} (cos {Number(p.cosine).toFixed(3)}) — {p.verdict}</div>
            ))}
            {circ.pairs.length === 0 && <EmptyState>No near-duplicate pairs. Embed texts first; pairs need vectors.</EmptyState>}
          </div>
        </Card>

        {/* Evidence tray + events */}
        <Card
          title="Copilot"
          description={`Evidence-bound — cites stored rows or says insufficient evidence.${modelStatus ? ` Generative: ${modelStatus.generativeModelConfigured ? 'on (validated)' : 'off (deterministic only)'}.` : ''}`}
        >
          <div className="flex flex-wrap gap-2">
            <Button onClick={() => askCopilot('summary')}>Summarize</Button>
            <Button onClick={() => askCopilot('propose-gaps')}>Propose gaps</Button>
            <Button onClick={() => askCopilot('propose-hypotheses')}>Propose hypotheses</Button>
            <Button onClick={() => askCopilot('draft', { hypothesisIds: hyps.map(h => h.id) })}>Draft assessment</Button>
          </div>
          {copilot && (
            <pre className="mt-2 text-[11px] text-tactical-text bg-tactical-dark border border-tactical-border rounded p-2 overflow-x-auto max-h-64 overflow-y-auto whitespace-pre-wrap">
              {JSON.stringify(copilot.data, null, 1).slice(0, 4000)}
            </pre>
          )}
          {grounding && grounding.batches > 0 && (
            <div className="mt-2 text-[11px] text-tactical-muted">
              Grounding: attribution {grounding.attributionRate ?? '—'} · refusal {grounding.refusalRate ?? '—'} ·
              unsupported {grounding.unsupportedRate ?? '—'} · citation validity {grounding.citationValidity ?? '—'} ·
              ({grounding.batches} batches, {grounding.statements} statements)
            </div>
          )}
        </Card>
        <Card
          title="Add evidence"
          description="Lawful sources only — no credentials, no private data."
        >
          <div className="flex flex-wrap gap-2">
            <select value={addKind} onChange={(e) => setAddKind(e.target.value)}
              aria-label="Evidence kind" className={`${inputCls} w-auto`}>
              <option value="document">Document / URL</option>
              <option value="observation">Analyst note</option>
              <option value="structured">CSV/JSON file</option>
            </select>
            {addKind === 'structured' ? (
              <input type="file" accept=".csv,.json" onChange={(e) => e.target.files[0] && addEvidence(e.target.files[0])}
                className="text-xs text-tactical-muted" />
            ) : (<>
              {addKind === 'document' && (
                <input value={addUrl} onChange={(e) => setAddUrl(e.target.value)} placeholder="Public https URL (optional)"
                  className={`${inputCls} w-56`} />
              )}
              <input value={addText} onChange={(e) => setAddText(e.target.value)}
                placeholder={addKind === 'observation' ? 'Field note (attributed to you)' : 'Pasted excerpt (optional if URL given)'}
                className={`${inputCls} flex-1`} />
              <Button variant="primary" onClick={() => addEvidence(null)}>Intake</Button>
            </>)}
          </div>
        </Card>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          <Card title="Evidence tray" description="Recent 50 — click a row to copy its id, ⓘ for provenance.">
            <div className="max-h-56 overflow-y-auto flex flex-col mb-2">
              {evidence.map(e => {
                const tier = e.provenanceClass || (e.synthetic ? 'SYNTHETIC' : 'UNVERIFIED');
                const tone = tier === 'REAL' ? 'green' : tier === 'SYNTHETIC' ? 'amber' : 'blue';
                const open = provFor === e.id;
                return (
                  <div key={e.id} className="border-b border-tactical-border">
                    <div className="flex items-center gap-2">
                      <button onClick={() => { try { navigator.clipboard?.writeText(e.id); } catch { /* ignore — clipboard copy is best-effort */ } }}
                        className="text-left text-xs px-2 py-1.5 hover:bg-black/5 flex items-center gap-2 flex-1">
                        <Badge tone={tone}>{tier}</Badge>
                        <span className="text-tactical-text">{e.sourceType}</span>
                        <span className="text-tactical-muted ml-auto">{e.strength} · {String(e.id).slice(0, 8)}</span>
                      </button>
                      <button onClick={() => setProvFor(open ? null : e.id)} aria-label="Provenance"
                        className="text-xs text-tactical-muted px-2">ⓘ</button>
                    </div>
                    {open && (
                      <div className="text-[11px] text-tactical-muted px-2 pb-2">
                        <div>model {e.modelId || '—'} rev {(e.modelRevision || '').slice(0, 12) || '—'} · {e.ingestMethod || ''}</div>
                        <div>sha256 {(e.sha256 || '').slice(0, 24) || '—'}…</div>
                        <div>publisher {e.publisher || '—'} · observed {e.observedAt || '—'} · collected {e.collectedAt || '—'}</div>
                        {e.sourceUri && <div className="truncate">src: {e.sourceUri}</div>}
                        {e.transformChain && <div>chain: {e.transformChain}</div>}
                        {e.analystNote && <div className="text-tactical-text">{e.analystNote}</div>}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
            <div className="flex flex-wrap gap-2 items-center border-t border-tactical-border pt-2">
              <input value={promote.evidenceId} onChange={(e) => setPromote({ ...promote, evidenceId: e.target.value })}
                placeholder="Evidence id to promote" aria-label="Evidence id to promote" className={`${inputCls} w-56`} />
              <input value={promote.reviewer} onChange={(e) => setPromote({ ...promote, reviewer: e.target.value })}
                placeholder="Reviewer" aria-label="Reviewer" className={`${inputCls} w-28`} />
              <input value={promote.justification} onChange={(e) => setPromote({ ...promote, justification: e.target.value })}
                placeholder="Justification (min 10 chars)" aria-label="Justification" className={`${inputCls} flex-1`} />
              <Button onClick={doPromote} title="UNVERIFIED → REAL; SYNTHETIC never promotable">Promote</Button>
            </div>
            <p className="text-[11px] text-tactical-muted mt-1">Only REAL links to hypotheses or packs. SYNTHETIC stays quarantined.</p>
          </Card>
          <Card title={`Timeline (${events.length} events)`}>
            <div className="max-h-56 overflow-y-auto text-[13px] flex flex-col gap-1">
              {events.map(ev => <div key={ev.id} className="text-tactical-text">• {ev.observedAt ? new Date(ev.observedAt).toLocaleDateString() : 'undated'} [{ev.timePrecision}] — {ev.title}</div>)}
            </div>
          </Card>
        </div>
      </>)}
    </div>
  );
}
