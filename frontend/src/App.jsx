import { useState, useEffect, useCallback } from 'react';
import { Compass, Crosshair, Layers, Activity, Radio, Plus, ChevronRight, ShieldCheck, SlidersHorizontal, ArrowUpRight, Search, Sun, Moon, Monitor } from './icons';
import { API_BASE, apiFetch as fetch, ApiEventSource as EventSource, setSessionApiKey } from './http';
import Dropzone from './components/Dropzone';
import { createTaskId } from './utils/taskId';
import EvaluationDashboard from './components/EvaluationDashboard';
import JobSidebar from './components/JobSidebar';
import JobRunner from './components/JobRunner';
import AgentChat from './components/AgentChat';
import BoundingBoxSelector from './components/BoundingBoxSelector';
import MissionBlotter from './components/MissionBlotter';
import Watches from './components/Watches';
import InvestigationWorkspace from './components/InvestigationWorkspace';


// Four destinations max (design discipline D6). Watches graduated from the
// SEARCH footer into a full view; jobs stay contextual to SEARCH.
const NAV_ITEMS = [
  { id: 'SEARCH', label: 'Scene explorer', icon: Compass },
  { id: 'INVESTIGATE', label: 'Investigations', icon: Layers },
  { id: 'EVALUATION', label: 'Evaluation', icon: Activity },
  { id: 'WATCHES', label: 'Standing watches', icon: Radio },
];

function ApiKeyForm() {
  const [error, setError] = useState(null);
  const connect = (event) => {
    event.preventDefault();
    const key = new FormData(event.currentTarget).get('apiKey')?.trim();
    if (!key) return;
    try {
      setSessionApiKey(key);
      window.location.reload();
    } catch {
      setError('Browser session storage is unavailable.');
    }
  };
  return (
    <form className="semantic-form" onSubmit={connect}>
      <input name="apiKey" type="password" aria-label="Atlas API key" placeholder="Enter the Atlas API key" required />
      <button className="atlas-primary">Connect</button>
      {error && <p role="alert">{error}</p>}
    </form>
  );
}

function App() {
  const [view, setView] = useState(() => new URLSearchParams(window.location.search).get('investigation') ? 'INVESTIGATE' : 'SEARCH'); // SEARCH, EVALUATION, INVESTIGATE, WATCHES
  const [jobs, setJobs] = useState([]);
  const [activeJobId, setActiveJobId] = useState(null);

  // Theme state
  const [theme, setTheme] = useState(() => {
    try { const saved = localStorage.getItem('atlas-theme'); return ['light', 'dark', 'system'].includes(saved) ? saved : 'light'; } catch { return 'light'; }
  });

  // Advanced search controls
  const [topK, setTopK] = useState(5);
  const [threshold, setThreshold] = useState(0.0);
  const [terrainClass, setTerrainClass] = useState("");

  // Hybrid Engine parameters
  const [searchMode, setSearchMode] = useState('HYBRID'); // VIT_ONLY, SPECTRAL_ONLY, HYBRID
  const [vitWeight, setVitWeight] = useState(0.70);
  const [ndviWeight, setNdviWeight] = useState(0.15);
  const [ndwiWeight, setNdwiWeight] = useState(0.10);
  const [brightnessWeight, setBrightnessWeight] = useState(0.05);

  // Spatial Search
  const [bounds, setBounds] = useState(null);
  const [bboxEnabled, setBboxEnabled] = useState(false);

  // real text→imagery search (GeoRSCLIP RS5M ViT-B/32, 512-D).
  // Results are retrieval candidates with provenance, not findings.
  const [textQuery, setTextQuery] = useState('');
  const [textResults, setTextResults] = useState(null);
  const [textSearching, setTextSearching] = useState(false);
  const [textErr, setTextErr] = useState(null);

  const runTextSearch = async () => {
    const q = textQuery.trim();
    if (!q || textSearching) return;
    setTextSearching(true);
    setTextErr(null);
    try {
      const r = await fetch(`${API_BASE}/text-search`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          text: q,
          topK,
          threshold,
          terrainClass: terrainClass || null,
        }),
      });
      const data = await r.json().catch(() => ({}));
      if (!r.ok) {
        setTextResults(null);
        setTextErr(data.unavailable
          ? 'Text search unavailable — GeoRSCLIP weights not loaded on the worker.'
          : (data.error || `Text search failed (${r.status})`));
      } else {
        setTextResults({ ...data, results: Array.isArray(data?.results) ? data.results : [], model: data?.model || {} });
      }
    } catch {
      setTextResults(null);
      setTextErr('Text search unreachable — backend may be down.');
    } finally {
      setTextSearching(false);
    }
  };

  const handleUpload = (file, missionOverrides = {}) => {
    const newJobId = Math.random().toString(36).substring(2, 15);
    const newTaskId = createTaskId();
    const newJob = {
      id: newJobId,
      filename: file.name,
      file: file,
      params: {
        topK: missionOverrides.topK ?? topK,
        threshold: missionOverrides.threshold ?? threshold,
        searchMode: missionOverrides.searchMode ?? searchMode,
        vitWeight: missionOverrides.vitWeight ?? vitWeight,
        ndviWeight: missionOverrides.ndviWeight ?? ndviWeight,
        ndwiWeight: missionOverrides.ndwiWeight ?? ndwiWeight,
        brightnessWeight: missionOverrides.brightnessWeight ?? brightnessWeight,
        terrainClass: missionOverrides.terrainClass ?? terrainClass,
        bounds: Object.hasOwn(missionOverrides, 'bounds') ? missionOverrides.bounds : bounds
      },
      status: 'UPLOADING',
      visualStatus: 'UPLOADING',
      taskId: newTaskId,
      events: [],
      results: [],
      queryStats: null,
      errorMsg: null,
      startTime: Date.now(),
      endTime: null
    };

    setJobs(prev => [newJob, ...prev].slice(0, 20));
    setActiveJobId(newJobId);
    try {
      const url = new URL(window.location.href);
      url.searchParams.set('mission', newTaskId);
      window.history.replaceState(null, '', url.toString());
    } catch { /* ignore — URL sync is best-effort */ }
  };

  // mission replay via ?mission=<taskId> (time-travel debugger)
  useEffect(() => {
    const controller = new AbortController();
    try {
      const mid = new URLSearchParams(window.location.search).get('mission');
      if (!mid) return;
      fetch(`${API_BASE}/mission/${encodeURIComponent(mid)}`, { signal: controller.signal })
        .then(r => r.ok ? r.json() : null)
        .then(state => {
          if (!state || controller.signal.aborted) return;
          const jid = `replay-${mid}`;
          const replayStatus = state.status === 'FAILED' ? 'ERROR' : state.status || 'UNKNOWN';
          setJobs(prev => [{
            id: jid, filename: `replay-${String(mid).slice(0,8)}`, file: null, params: state.searchFilters || {},
            status: replayStatus, visualStatus: replayStatus,
            taskId: mid, events: [], results: Array.isArray(state.results) ? state.results : [], queryStats: state.queryStats || null,
            errorMsg: state.error || null, startTime: Date.now(), endTime: ['COMPLETED', 'ERROR'].includes(replayStatus) ? Date.now() : null
          }, ...prev.filter(job => job.taskId !== mid)].slice(0, 20));
          setActiveJobId(jid);
        })
        .catch(() => { /* ignore — mission replay is best-effort */ });
    } catch { /* ignore — mission replay is best-effort */ }
    return () => controller.abort();
  }, []);

  const openNewUplink = () => {
    setActiveJobId(null);
    setBounds(null);
    setBboxEnabled(false);
    setView('SEARCH');
    try { const url = new URL(window.location.href); url.searchParams.delete('mission'); window.history.replaceState(null, '', url); } catch { /* URL sync is best-effort */ }
  };

  const updateJob = useCallback((jobId, updatesOrCallback) => {
    setJobs(prevJobs => prevJobs.map(j => {
      if (j.id === jobId) {
        const updates = typeof updatesOrCallback === 'function' ? updatesOrCallback(j) : updatesOrCallback;
        return { ...j, ...updates };
      }
      return j;
    }));
  }, []);

  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const applyTheme = () => {
      const resolved = theme === 'system' ? (media.matches ? 'dark' : 'light') : theme;
      document.documentElement.classList.remove('light', 'dark');
      document.documentElement.classList.add(resolved);
      document.documentElement.style.colorScheme = resolved;
    };
    applyTheme();
    try { localStorage.setItem('atlas-theme', theme); } catch { /* storage may be unavailable */ }
    media.addEventListener('change', applyTheme);
    return () => media.removeEventListener('change', applyTheme);
  }, [theme]);

  // Global SSE Subscription for pipeline updates (with backoff + banner)
  const [sseDown, setSseDown] = useState(false);
  const [backend, setBackend] = useState(null);

  // Refresh reachability so starting local services recovers without reload.
  useEffect(() => {
    const controller = new AbortController();
    let probing = false;
    const probe = async () => {
      if (probing) return;
      probing = true;
      try {
        const response = await fetch(`${API_BASE}/system/status`, {
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(5000)]),
        });
        if (response.status === 401) {
          if (!controller.signal.aborted) setBackend({ ok: false, unauthorized: true });
          return;
        }
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const data = await response.json();
        if (!controller.signal.aborted) setBackend({ ok: true, status: data.status, vectors: data.totalVectors });
      } catch {
        if (!controller.signal.aborted) setBackend({ ok: false });
      } finally { probing = false; }
    };
    probe();
    const timer = setInterval(probe, 15000);
    window.addEventListener('online', probe);
    return () => { controller.abort(); clearInterval(timer); window.removeEventListener('online', probe); };
  }, []);

  const streamReady = Boolean(backend?.ok && !backend?.unauthorized);
  useEffect(() => {
    if (!streamReady) return;
    let eventSource = null;
    let retryMs = 1000;
    let closed = false;
    let retryTimer;

    const connect = () => {
      if (closed) return;
      eventSource = new EventSource(`${API_BASE}/stream`);
      eventSource.onopen = () => { setSseDown(false); retryMs = 1000; };

      eventSource.addEventListener('status', (e) => {
        try {
          const payload = JSON.parse(e.data);
          if (import.meta.env.DEV) console.log("Global SSE Update:", payload);
          setSseDown(false);
          retryMs = 1000;

          const targetTaskId = payload.taskId;
          if (!targetTaskId || !payload.status) return;

          setJobs(prevJobs => prevJobs.map(j => {
            if (j.taskId === targetTaskId) {
              if (['COMPLETED', 'ERROR'].includes(j.status)) return j;
              let updates = { status: payload.status };

              // Keep intermediates so ExecutionPipeline doesn't freeze on SECURE_TRANSFER
              updates.events = [...j.events, payload].slice(-200);

              if (payload.status === 'COMPLETED') {
                updates.results = Array.isArray(payload.results) ? payload.results : [];
                updates.endTime = Date.now();
                if (payload.queryStats) {
                  updates.queryStats = payload.queryStats;
                }
              } else if (payload.status === 'FAILED' || payload.status === 'ERROR') {
                updates.status = 'ERROR';
                updates.visualStatus = 'ERROR';
                updates.endTime = Date.now();
                updates.errorMsg = payload.error || 'Unknown error occurred in processing pipeline.';
              }
              return { ...j, ...updates };
            }
            return j;
          }));
        } catch (err) {
          console.error("Error parsing global SSE data", err);
        }
      });

      eventSource.onerror = (error) => {
        if (error.status === 401 || error.status === 403) {
          eventSource.close();
          setBackend({ ok: false, unauthorized: true });
          return;
        }
        setSseDown(true);
        try { eventSource.close(); } catch { /* ignore — socket already closed */ }
        const delay = Math.min(retryMs, 15000) + Math.random() * 500;
        retryMs = Math.min(retryMs * 2, 15000);
        retryTimer = setTimeout(() => { if (!closed) connect(); }, delay);
      };
    };

    connect();

    return () => {
      closed = true;
      clearTimeout(retryTimer);
      try { eventSource && eventSource.close(); } catch { /* ignore — socket already closed */ }
    };
  }, [streamReady]);

  const currentNav = NAV_ITEMS.find(item => item.id === view);
  const title = view === 'INVESTIGATE' ? 'Follow the evidence.' : view === 'EVALUATION' ? 'Measure what matters.' : view === 'WATCHES' ? 'Keep the important in view.' : 'A clearer view of the world.';
  const subtitle = view === 'INVESTIGATE' ? 'Connect sources, test hypotheses, and build a traceable assessment.' : view === 'EVALUATION' ? 'Understand retrieval quality with transparent, reproducible benchmarks.' : view === 'WATCHES' ? 'Define an area of interest and revisit the signals that matter.' : 'Explore satellite imagery. Find the signal. Build your understanding.';

  return (
    <div className="atlas-app">
      <a className="skip-link" href="#workspace">Skip to workspace</a>
      <aside className="atlas-sidebar">
        <a className="atlas-brand" href="#" onClick={e => { e.preventDefault(); setView('SEARCH'); }} aria-label="Atlas home">
          <span className="brand-symbol"><Compass size={25} strokeWidth={1.5} /></span>
          <span>atlas<span className="brand-caption">GEOSPATIAL INTELLIGENCE</span></span>
        </a>
        <button className="new-analysis" onClick={openNewUplink}><Plus size={17} /> New analysis <span>↗</span></button>
        <p className="sidebar-label">WORKSPACE</p>
        <nav className="atlas-nav" aria-label="Primary">
          {NAV_ITEMS.map(({ id, label, icon: Icon }) => <button key={id} onClick={() => setView(id)} aria-current={view === id ? 'page' : undefined} className={view === id ? 'is-active' : ''}><Icon size={18} strokeWidth={1.7} /><span>{label}</span>{view === id && <span className="nav-marker" />}</button>)}
        </nav>
        <div className="sidebar-note"><span className="sidebar-label">BUILT FOR DISCOVERY</span><div className="mini-orbit" aria-hidden="true"><Crosshair size={31} strokeWidth={1} /></div><h3>Every scene has a story.</h3><p>From multispectral imagery to evidence you can trace.</p><span className="sidebar-note-tag"><ShieldCheck size={13} /> Provenance first</span></div>
        <div className="sidebar-bottom"><span className="workspace-avatar">A</span><div><strong>Analyst workspace</strong><span>Local environment</span></div><span className="workspace-dot" /></div>
      </aside>
      <div className="atlas-body">
        <header className="atlas-topbar">
          <div className="breadcrumb"><span>Workspace</span><ChevronRight size={13} /><strong>{currentNav.label}</strong></div>
          <div className="topbar-tools"><span className={`connection-status ${backend?.ok ? 'connected' : backend ? 'offline' : ''}`} role="status"><i />{backend ? backend.ok ? 'Services connected' : 'Services offline' : 'Connecting'}</span><span className="topbar-divider" /><label className="theme-picker"><span className="sr-only">Color theme</span>{theme === 'dark' ? <Moon size={15} /> : theme === 'system' ? <Monitor size={15} /> : <Sun size={15} />}<select aria-label="Color theme" value={theme} onChange={e => setTheme(e.target.value)}><option value="light">Light</option><option value="dark">Dark</option><option value="system">System</option></select></label></div>
        </header>
        <main id="workspace" className="atlas-main">
          <div className="page-intro"><div><p className="eyebrow">{view === 'SEARCH' ? 'OBSERVE · EXPLORE · UNDERSTAND' : 'ATLAS WORKSPACE'}</p><h1>{title}</h1><p className="page-description">{subtitle}</p></div><span className="intro-index">{String(NAV_ITEMS.findIndex(item => item.id === view) + 1).padStart(2, '0')}<span> / 04</span></span></div>
          {backend?.unauthorized && <ApiKeyForm />}
          {backend && !backend.ok && !backend.unauthorized && <div className="service-notice" role="status"><Radio size={16} /><p><strong>Your workspace is ready.</strong> Connect the local backend to search imagery and save investigations.</p><span>Offline</span></div>}
          {sseDown && backend?.ok && <div className="service-notice" role="status"><Radio size={16} /><p>Live updates are reconnecting. Your current workspace remains available.</p></div>}
          <div hidden={view !== 'SEARCH'}>
            {jobs.length > 0 && <JobSidebar jobs={jobs} activeJobId={activeJobId} setActiveJobId={setActiveJobId} onNewUplink={openNewUplink} />}
            <div hidden={activeJobId !== null} className="explorer-layout">
              <div className="explorer-primary">
                <section className="scene-banner" aria-label="Multispectral scene analysis">
                  <div className="scene-banner-copy"><span className="scene-kicker"><span /> THE SCENE EXPLORER</span><h2>New perspectives.<br />Deeper understanding.</h2><p>Find similar landscapes through<br />semantic and spectral signatures.</p><div className="scene-tags"><span><Layers size={13} /> 6-band imagery</span><span><Crosshair size={13} /> Prithvi powered</span></div></div>
                  <div className="contour-map" aria-hidden="true"><svg viewBox="0 0 420 300" preserveAspectRatio="xMidYMid slice"><defs><pattern id="atlas-grid" width="35" height="35" patternUnits="userSpaceOnUse"><path d="M35 0H0V35" fill="none" stroke="currentColor" strokeWidth=".5" opacity=".15" /></pattern></defs><rect width="420" height="300" fill="url(#atlas-grid)" />{Array.from({length: 14}, (_, i) => <ellipse key={i} cx="254" cy="142" rx={30+i*15} ry={20+i*10} transform="rotate(-36 254 142)" fill="none" stroke="currentColor" strokeWidth={i % 3 === 0 ? '1.3' : '.7'} opacity={.24 + (i%3)*.09} />)}<path d="M83 300C131 232 152 257 180 201S222 202 246 143 300 109 319 62 381 40 397 0" stroke="#d4e4c6" strokeWidth="2" fill="none" opacity=".6" /><path d="M231 142h46m-23-23v46" stroke="#e1edcc" strokeWidth="1" /><circle cx="254" cy="142" r="8" fill="none" stroke="#e1edcc" /><circle cx="254" cy="142" r="3" fill="#e1edcc" /></svg><span className="map-notation">SPECTRAL LANDSCAPE / CONCEPT VIEW</span><span className="map-north">N ↑</span></div>
                </section>
                <Dropzone onUpload={handleUpload} />
                <section className="semantic-card"><div className="section-heading"><span className="section-icon"><Search size={17} /></span><div><h2>Search in your own words</h2><p>Discover imagery with a natural language description.</p></div><span className="model-tag">GeoRSCLIP</span></div><form onSubmit={e => {e.preventDefault(); runTextSearch();}} className="semantic-form"><input aria-label="Describe the imagery to find" value={textQuery} onChange={e => setTextQuery(e.target.value)} placeholder="Try “a solar farm near a river”" /><button className="atlas-primary" disabled={textSearching || !textQuery.trim()}>{textSearching ? 'Searching…' : 'Find scenes'}<ArrowUpRight size={15}/></button></form>{textErr && <p className="inline-error" role="alert">{textErr}</p>}{textResults && <div className="text-results" aria-live="polite"><p>{textResults.results.length} retrieval candidates · {textResults.model.model || 'GeoRSCLIP'}{textResults.model.revision ? ` @ ${String(textResults.model.revision).slice(0, 7)}` : ''}</p>{textResults.results.length === 0 ? <p>No scenes matched this description. Try a broader landscape description.</p> : textResults.results.map((r, i) => <div key={r.filename || i}><span>{r.filename || 'Unnamed scene'}<small>{r.terrainClass}</small></span><code>{Number.isFinite(Number(r.score)) ? Number(r.score).toFixed(3) : '—'}</code></div>)}<small>Candidates are similarity matches, not verified findings.</small></div>}</section>
              </div>
              <aside className="search-settings"><div className="settings-header"><span className="section-icon"><SlidersHorizontal size={17} /></span><div><h2>Search parameters</h2><p>Fine-tune your next analysis</p></div></div><div className="settings-content"><label className="range-field"><span>Result count <strong>{topK.toString().padStart(2, '0')}</strong></span><input aria-label="Result count" type="range" min="1" max="20" value={topK} onChange={e => setTopK(Number(e.target.value))}/><small><span>1 match</span><span>20 matches</span></small></label><label className="range-field"><span>Similarity threshold <strong>{threshold.toFixed(2)}</strong></span><input aria-label="Similarity threshold" type="range" min="0" max="1" step="0.05" value={threshold} onChange={e => setThreshold(Number(e.target.value))}/><small><span>Broader</span><span>More precise</span></small></label><label className="settings-field">Terrain class<select value={terrainClass} onChange={e => setTerrainClass(e.target.value)}><option value="">All landscapes</option>{[['AnnualCrop','Annual crop'],['Forest','Forest'],['HerbaceousVegetation','Herbaceous vegetation'],['Highway','Highway'],['Industrial','Industrial'],['Pasture','Pasture'],['PermanentCrop','Permanent crop'],['Residential','Residential'],['River','River'],['SeaLake','Sea / lake']].map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label><label className="settings-field">Retrieval engine<select value={searchMode} onChange={e => setSearchMode(e.target.value)}><option value="HYBRID">Hybrid · semantic + spectral</option><option value="PRITHVI_ONLY">Prithvi · semantic</option><option value="SPECTRAL_ONLY">Spectral · physical signatures</option></select></label><p className="engine-description">{searchMode === 'HYBRID' ? 'Combines visual understanding with vegetation, water, and brightness signatures.' : searchMode === 'PRITHVI_ONLY' ? 'Matches scenes using the Prithvi foundation model’s visual embeddings.' : 'Matches vegetation, water, and surface brightness measurements.'}</p>{searchMode === 'HYBRID' && <details className="advanced-settings"><summary>Advanced weights<SlidersHorizontal size={14}/></summary><div className="weights">{[['Prithvi',vitWeight,setVitWeight],['Vegetation · NDVI',ndviWeight,setNdviWeight],['Water · NDWI',ndwiWeight,setNdwiWeight],['Brightness',brightnessWeight,setBrightnessWeight]].map(([label,value,setter]) => <label className="weight-field" key={label}><span>{label}<strong>{value.toFixed(2)}</strong></span><input aria-label={`${label} weight`} type="range" min="0" max="1" step="0.05" value={value} onChange={e => setter(Number(e.target.value))}/></label>)}<p>Total: {(vitWeight+ndviWeight+ndwiWeight+brightnessWeight).toFixed(2)}{Math.abs(vitWeight+ndviWeight+ndwiWeight+brightnessWeight-1) > .01 ? ' · normalized by the engine' : ''}</p></div></details>}<BoundingBoxSelector bounds={bounds} setBounds={setBounds} enabled={bboxEnabled} setEnabled={setBboxEnabled}/></div><div className="settings-footnote"><ShieldCheck size={15}/><span>Retrieval is a starting point. <br/>Always verify against source evidence.</span></div></aside>
            </div>
          </div>
          {/* Runners remain mounted while navigating so uploads finish safely. */}
          <div hidden={view !== 'SEARCH'}>{jobs.map(job => <JobRunner key={job.id} job={job} isActive={view === 'SEARCH' && job.id === activeJobId} updateJob={updateJob}/>)}</div>
          {view === 'INVESTIGATE' && <InvestigationWorkspace apiBase={API_BASE}/>}
          {view === 'WATCHES' && <Watches apiBase={API_BASE}/>}
          {view === 'EVALUATION' && <EvaluationDashboard onBack={() => setView('SEARCH')}/>}
          {view === 'SEARCH' && <MissionBlotter jobs={jobs} apiBase={API_BASE}/>}
          <footer className="atlas-footer"><span><Compass size={13}/> ATLAS <i/> Geospatial intelligence workspace</span><span>Observe with curiosity. Assess with evidence.</span></footer>
        </main>
      </div>
      <AgentChat onLaunchSearch={(file, overrides) => {setView('SEARCH'); handleUpload(file, overrides);}}/>
    </div>
  );
}

export default App;
