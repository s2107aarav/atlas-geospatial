import { apiFetch as fetch } from '../http';
import { useState, useMemo, useRef, useEffect } from 'react';
import Map, { Marker, NavigationControl, ScaleControl } from '@vis.gl/react-maplibre';
import 'maplibre-gl/dist/maplibre-gl.css';
import { Crosshair, Layers } from '../icons';
import ExplainabilityPanel from './ExplainabilityPanel';
import TimeSlider from './TimeSlider';
import { latLonToMGRS, formatGeodetic } from '../utils/mgrs';
import { getBasemapStyle, MOSAIC_YEARS } from '../utils/mapStyle';
import './MapResults.css';

const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

// Measured retrieval confidence: the backend hybrid display score
// (cosine-derived, L2-normalized Prithvi + spectral synthesis). Constant
// across basemap years — we hold one measurement, not a time series.
const matchScore = (d) => Number(d?.similarityScore ?? d?.hybridScore ?? d?.vitScore ?? 0);

// Real per-target spectral difference vs the query capture. Both sides are
// stored telemetry (result row + queryStats), so the delta is measured.
const spectralDelta = (d, q) => {
  if (!d || !q) return null;
  const num = (v) => (Number.isFinite(Number(v)) ? Number(v) : null);
  const qNdvi = num(q.queryNdvi), qNdwi = num(q.queryNdwi), qB = num(q.queryBrightness);
  const rNdvi = num(d.ndvi), rNdwi = num(d.ndwi), rB = num(d.brightness);
  if (qNdvi == null || rNdvi == null) return null;
  return {
    dNdvi: rNdvi - qNdvi,
    dNdwi: (qNdwi != null && rNdwi != null) ? rNdwi - qNdwi : null,
    dBright: (qB != null && rB != null) ? rB - qB : null,
  };
};
const fmtSigned = (v, digits = 3) => {
  if (v == null || !Number.isFinite(v)) return '—';
  const s = v.toFixed(digits);
  return v >= 0 ? `+${s}` : s;
};

const hasCoordinates = result =>
  Number.isFinite(result?.latitude) && Number.isFinite(result?.longitude);
const isSynthetic = result => (result.georefQuality || 'synthetic').toLowerCase() === 'synthetic';

function focusResult(map, result) {
  if (!map || !hasCoordinates(result)) return;
  map.easeTo({
    center: [result.longitude, result.latitude],
    zoom: map.getZoom(),
    duration: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 550,
  });
}

export default function MapResults({ results = [], queryStats, taskId, queryImgSrc }) {
  const [selectedIdx, setSelectedIdx] = useState(0);
  const [storyMode] = useState(() => new URLSearchParams(window.location.search).get('story') === 'flood-koln');
  const [year, setYear] = useState(storyMode ? '2023' : null);
  const [lastMosaicYear, setLastMosaicYear] = useState(storyMode ? '2023' : MOSAIC_YEARS.at(-1));
  const [retry, setRetry] = useState(0);
  const [tileStatus, setTileStatus] = useState('loading');
  const mapRef = useRef(null);
  const receivedTile = useRef(false);
  const hasResults = results.length > 0;
  const activeResult = results[selectedIdx] || results[0];
  const firstMappable = results.find(hasCoordinates);
  const allSyntheticGeo = hasResults && results.every(isSynthetic);
  const [initialView] = useState(() => {
    if (storyMode) return { latitude: 50.94, longitude: 6.96, zoom: 11 };
    if (firstMappable) return { latitude: firstMappable.latitude, longitude: firstMappable.longitude, zoom: 13 };
    return { latitude: 48.8566, longitude: 2.3522, zoom: 4 };
  });
  const sourceId = `imagery-${year || 'esri'}-${retry}`;
  const basemapStyle = useMemo(() => getBasemapStyle(year, sourceId), [year, sourceId]);

  useEffect(() => {
    if (tileStatus !== 'loading') return undefined;
    const timer = setTimeout(() => {
      setTileStatus(receivedTile.current ? 'ready' : 'unavailable');
    }, 12000);
    return () => clearTimeout(timer);
  }, [sourceId, tileStatus]);

  const selectBasemap = nextYear => {
    if (nextYear === year) return;
    if (nextYear) setLastMosaicYear(nextYear);
    receivedTile.current = false;
    setTileStatus('loading');
    setYear(nextYear);
  };

  const retryImagery = () => {
    receivedTile.current = false;
    setTileStatus('loading');
    setRetry(value => value + 1);
  };

  const selectResult = index => {
    setSelectedIdx(index);
    focusResult(mapRef.current, results[index]);
  };

  // Measured two-capture comparison (triage/delta over stored telemetry).
  const [cmpA, setCmpA] = useState(taskId || '');
  const [cmpB, setCmpB] = useState('');
  const [cmpOut, setCmpOut] = useState(null);
  const [cmpMsg, setCmpMsg] = useState(null);
  const [cmpBusy, setCmpBusy] = useState(false);

  const runCompare = async () => {
    if (!cmpA.trim() || !cmpB.trim()) {
      setCmpMsg('Two task ids needed — Task A defaults to this search; copy Task B from the Mission blotter.');
      return;
    }
    setCmpBusy(true);
    setCmpMsg(null);
    try {
      const r = await fetch(`${API_BASE}/triage/delta`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ taskA: cmpA.trim(), taskB: cmpB.trim() }),
      });
      const d = await r.json().catch(() => ({}));
      if (!r.ok) {
        setCmpOut(null);
        setCmpMsg(d.error || `Compare failed (${r.status})`);
      } else {
        setCmpOut(d);
      }
    } catch {
      setCmpOut(null);
      setCmpMsg('Compare unreachable — backend may be down.');
    } finally {
      setCmpBusy(false);
    }
  };

  const imageryName = year ? `Sentinel-2 · ${year}` : 'Esri World Imagery';

  return (
    <section className="results-atlas" aria-labelledby={`results-map-${taskId}`}>
      <header className="results-atlas-heading">
        <div>
          <h2 id={`results-map-${taskId}`}>Results map</h2>
          {allSyntheticGeo && <p>EuroSAT pins are illustrative locations.</p>}
        </div>
        <div className="results-atlas-mode" role="group" aria-label="Imagery source">
          <button type="button" aria-pressed={year === null} onClick={() => selectBasemap(null)}>Esri imagery</button>
          <button type="button" aria-pressed={year !== null} onClick={() => selectBasemap(lastMosaicYear)}>Sentinel-2 by year</button>
        </div>
      </header>

      <div className="results-atlas-layout">
        <div className="results-atlas-map-card">
          <div className="results-atlas-canvas">
            <Map ref={mapRef} initialViewState={initialView} mapStyle={basemapStyle}
              styleDiffing={false} maxPitch={0} dragRotate={false} renderWorldCopies={false}
              scrollZoom={false} attributionControl={{ compact: true }}
              onSourceData={event => {
                if (event.sourceId !== sourceId) return;
                if (event.tile?.hasData()) receivedTile.current = true;
                if (receivedTile.current && event.isSourceLoaded) setTileStatus('ready');
              }}
              onIdle={event => {
                if (event.target.getSource(sourceId) && event.target.isSourceLoaded(sourceId)) {
                  setTileStatus(receivedTile.current ? 'ready' : 'unavailable');
                }
              }}>
              <NavigationControl position="top-right" showCompass={false} />
              <ScaleControl position="bottom-left" />
              {results.map((result, index) => hasCoordinates(result) && (
                <Marker key={result.filename || index} latitude={result.latitude} longitude={result.longitude}
                  anchor="center" pitchAlignment="viewport" rotationAlignment="viewport">
                  <button type="button"
                    className="results-atlas-pin"
                    aria-label={`Select match ${index + 1}: ${result.terrainClass}`}
                    aria-pressed={index === selectedIdx}
                    onClick={() => selectResult(index)}>
                    <span className="results-atlas-pin-number" aria-hidden="true">{index + 1}</span>
                  </button>
                </Marker>
              ))}
            </Map>
            {hasCoordinates(activeResult) && (
              <button type="button" className="results-atlas-recenter" title="Recenter on selected match"
                aria-label="Recenter on selected match" onClick={() => focusResult(mapRef.current, activeResult)}>
                <Crosshair size={16} aria-hidden="true" />
              </button>
            )}
            {tileStatus !== 'ready' && (
              <div className="results-atlas-tile-status" role="status">
                {tileStatus === 'loading' ? `Loading ${imageryName}…` : `${imageryName} tiles are unavailable.`}
                {tileStatus === 'unavailable' && (
                  <button type="button" onClick={retryImagery}>Retry imagery</button>
                )}
              </div>
            )}
          </div>

          <div className="results-atlas-map-footer">
            <div className="results-atlas-source">
              <Layers size={16} aria-hidden="true" />
              <div>
                <strong>{imageryName}</strong>
                <p>{year ? 'EOX cloudless annual mosaic' : 'Capture dates vary by location'}</p>
              </div>
            </div>
            {year && <TimeSlider years={MOSAIC_YEARS} year={year} onSelect={selectBasemap} />}
          </div>
        </div>

        <aside className="results-atlas-matches" aria-label="Ranked matches">
          <header><h3>Ranked matches</h3><span>{results.length}</span></header>
          {hasResults ? (
            <ol>
              {results.map((result, index) => {
                const score = matchScore(result);
                const delta = spectralDelta(result, queryStats);
                return (
                  <li key={result.filename || index}>
                    <button type="button" aria-pressed={selectedIdx === index} onClick={() => selectResult(index)}>
                      <span className="results-atlas-rank">{index + 1}</span>
                      <span className="results-atlas-match-name">
                        <strong>{result.terrainClass || 'Unknown class'}</strong>
                        <small title={result.filename}>{result.filename?.split('/').at(-1)}</small>
                      </span>
                      <span className="results-atlas-match-score">
                        <strong title="Retrieval similarity">{(score * 100).toFixed(1)}%</strong>
                        {delta && <small title="Measured NDVI difference against the query">ΔNDVI {fmtSigned(delta.dNdvi)}</small>}
                      </span>
                    </button>
                  </li>
                );
              })}
            </ol>
          ) : <p className="results-atlas-empty">No matches for this analysis.</p>}
          {hasCoordinates(activeResult) && (
            <footer>
              <span>{isSynthetic(activeResult) ? 'Illustrative pin' : 'Selected pin'}</span>
              <strong>{formatGeodetic(activeResult.latitude, activeResult.longitude)}</strong>
              <span>{latLonToMGRS(activeResult.latitude, activeResult.longitude)}</span>
            </footer>
          )}
        </aside>
      </div>

      {/* Measured change — two captures. Real backend telemetry (triage/delta
          over stored query spectra): ΔNDVI / ΔNDWI / Δbrightness plus a
          heuristic verdict. Nothing is projected or interpolated. */}
      <div className="w-full mt-4 bg-tactical-panel border border-tactical-border rounded p-3">
        <div className="text-xs font-semibold text-tactical-text">Measured change — two captures</div>
        <p className="text-[11px] text-tactical-muted mt-0.5">
          Task A defaults to this search. Paste a second task id (Mission blotter) to compare two processed captures.
        </p>
        <div className="flex flex-wrap gap-2 mt-2 items-center">
          <input value={cmpA} onChange={(e) => setCmpA(e.target.value)} placeholder="Task A id"
            aria-label="Task A id" className="bg-tactical-panel border border-tactical-border text-tactical-text text-xs px-2 h-8 rounded w-64 max-w-full" />
          <input value={cmpB} onChange={(e) => setCmpB(e.target.value)} placeholder="Task B id"
            aria-label="Task B id" className="bg-tactical-panel border border-tactical-border text-tactical-text text-xs px-2 h-8 rounded w-64 max-w-full" />
          <button type="button" disabled={cmpBusy} onClick={runCompare}
            className="px-3 h-8 rounded border border-tactical-border text-tactical-text text-xs hover:bg-black/5 disabled:opacity-50">
            {cmpBusy ? 'Comparing…' : 'Compare'}
          </button>
        </div>
        {cmpMsg && <div className="text-[11px] text-tactical-warning mt-2">{cmpMsg}</div>}
        {cmpOut && (
          <div className="text-xs text-tactical-text mt-2">
            ΔNDVI {fmtSigned(cmpOut.deltaNdvi)} · ΔNDWI {fmtSigned(cmpOut.deltaNdwi)} ·
            Δbright {cmpOut.deltaBrightness != null ? fmtSigned(Number(cmpOut.deltaBrightness), 1) : '—'} · verdict:{' '}
            <strong>{cmpOut.verdict}</strong>{' '}
            <span className="text-tactical-muted">(baseline n={cmpOut.baselinePairs ?? 0})</span>
            {cmpOut.method && <div className="text-[11px] text-tactical-muted mt-0.5">{cmpOut.method}</div>}
          </div>
        )}
      </div>

      {/* Embedded Explainability & Multispectral Diagnostics Dashboard */}
      {hasResults && activeResult && (
        <div className="mt-6 w-full">
            <ExplainabilityPanel
                result={activeResult}
                queryStats={queryStats}
                taskId={taskId}
                queryImgSrc={queryImgSrc}
            />
        </div>
      )}
    </section>
  );
}
