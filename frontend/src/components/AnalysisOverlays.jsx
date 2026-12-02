import ApiImage from './ApiImage';
import { useMediaUrl } from '../utils/useMediaUrl';
import { useEffect, useRef, useState } from 'react';
import { EmptyState, inputCls } from './ui';
import { filterByScore } from '../utils/overlay';

// investigator imagery overlays — all client-side. Before/after
// swipe, change-mask overlay, detection boxes, and evidence-basis readout.
// Every section answers "what is this based on" from the loaded artifact
// (file name/URL + method + model + parents). Nothing here is ground truth:
// masks/detections are model outputs with provenance shown alongside.
function useObjectUrl() {
  const [url, setUrl] = useState(null);
  useEffect(() => () => { if (url) URL.revokeObjectURL(url); }, [url]);
  const [name, setName] = useState(null);
  const load = (file) => {
    if (!file) return;
    try { URL.revokeObjectURL(url); } catch { /* ignore */ }
    setUrl(URL.createObjectURL(file));
    setName(file.name);
  };
  return { url, name, load };
}

function ImgSource({ label, onFile, onUrl, url }) {
  return (
    <div className="flex flex-wrap gap-1 items-center">
      <span className="text-tactical-muted w-14">{label}</span>
      <label className={`${inputCls} w-auto cursor-pointer`}>
        File…
        <input type="file" accept="image/*" className="hidden"
          onChange={(e) => e.target.files[0] && onFile(e.target.files[0])} />
      </label>
      <input placeholder="…or image URL" aria-label={`${label} URL`} className={`${inputCls} flex-1`}
        onChange={(e) => onUrl(e.target.value)} />
      {url && <span className="text-[11px] text-tactical-muted truncate max-w-40" title={url}>{url.slice(0, 48)}</span>}
    </div>
  );
}

function BeforeAfter() {
  const before = useObjectUrl();
  const after = useObjectUrl();
  const [beforeUrl, setBeforeUrl] = useState('');
  const [afterUrl, setAfterUrl] = useState('');
  const [slider, setSlider] = useState(50);
  const [dateA, setDateA] = useState('');
  const [dateB, setDateB] = useState('');
  const b = before.url || beforeUrl || null;
  const a = after.url || afterUrl || null;
  return (
    <div className="flex flex-col gap-2">
      <ImgSource label="Before" onFile={before.load} onUrl={setBeforeUrl} url={before.name || beforeUrl} />
      <input value={dateA} onChange={(e) => setDateA(e.target.value)} placeholder="before date (as labeled by source)"
        aria-label="Before date" className={`${inputCls} w-56`} />
      <ImgSource label="After" onFile={after.load} onUrl={setAfterUrl} url={after.name || afterUrl} />
      <input value={dateB} onChange={(e) => setDateB(e.target.value)} placeholder="after date (as labeled by source)"
        aria-label="After date" className={`${inputCls} w-56`} />
      {b && a ? (
        <>
          <div className="relative w-full overflow-hidden rounded border border-tactical-border select-none">
            <ApiImage src={a} alt="After" className="w-full block" draggable={false} />
            <ApiImage src={b} alt="Before" draggable={false} className="absolute inset-0 w-full h-full object-cover"
              style={{ clipPath: `inset(0 ${100 - slider}% 0 0)` }} />
            <div className="absolute top-0 bottom-0 bg-tactical-accent" style={{ left: `${slider}%`, width: 2 }} />
          </div>
          <input type="range" min="0" max="100" value={slider} aria-label="Swipe position"
            onChange={(e) => setSlider(Number(e.target.value))} className="w-full accent-tactical-accent h-1" />
          <div className="text-[11px] text-tactical-muted">
            Left {Math.round(slider)}%: before ({dateA || 'date as labeled'}) · {(before.name || beforeUrl || '').slice(0, 60)} —
            right: after ({dateB || 'date as labeled'}). Swipe compares pixels, not findings.
          </div>
        </>
      ) : <EmptyState>Load a before and an after image (files stay local, or paste STAC thumbnail URLs).</EmptyState>}
    </div>
  );
}

function MaskOverlay() {
  const base = useObjectUrl();
  const [baseUrl, setBaseUrl] = useState('');
  const [maskName, setMaskName] = useState(null);
  const [stats, setStats] = useState(null);
  const [opacity, setOpacity] = useState(0.55);
  const canvasRef = useRef(null);
  const [maskCanvas, setMaskCanvas] = useState(null);
  const [maskError, setMaskError] = useState(null);

  const onMask = async (file) => {
    if (!file) return;
    setMaskName(file.name);
    setMaskError(null);
    let bmp;
    try { bmp = await createImageBitmap(file); }
    catch { setMaskError('This mask image could not be read. Choose a valid PNG.'); return; }
    const c = document.createElement('canvas');
    c.width = bmp.width;
    c.height = bmp.height;
    const ctx = c.getContext('2d', { willReadFrequently: true });
    ctx.drawImage(bmp, 0, 0);
    bmp.close();
    const px = ctx.getImageData(0, 0, c.width, c.height).data;
    let changed = 0;
    const total = c.width * c.height;
    for (let i = 3; i < px.length; i += 4) if (px[i] > 127) changed += 1;
    setStats({ changed, total, fraction: changed / total, w: c.width, h: c.height });
    setMaskCanvas(c);
  };

  const baseSrc = useMediaUrl(base.url || baseUrl);
  useEffect(() => {
    const out = canvasRef.current;
    if (!out || !baseSrc || !maskCanvas) return;
    let cancelled = false;
    const img = new Image();
    img.onload = () => {
      if (cancelled) return;
      out.width = img.naturalWidth;
      out.height = img.naturalHeight;
      const ctx = out.getContext('2d');
      ctx.drawImage(img, 0, 0);
      ctx.globalAlpha = opacity;
      ctx.drawImage(maskCanvas, 0, 0, out.width, out.height);
      ctx.globalAlpha = 1;
    };
    img.onerror = () => { if (!cancelled) setMaskError('Base image could not be loaded.'); };
    img.src = baseSrc;
    return () => { cancelled = true; };
  }, [baseSrc, maskCanvas, opacity]);

  return (
    <div className="flex flex-col gap-2">
      <ImgSource label="Base" onFile={base.load} onUrl={setBaseUrl} url={base.name || baseUrl} />
      <label className={`${inputCls} w-auto cursor-pointer`}>
        Mask PNG… (from detect_change.py)
        <input type="file" accept="image/png" className="hidden" onChange={(e) => e.target.files[0] && onMask(e.target.files[0])} />
      </label>
      <label className="flex gap-2 items-center text-xs text-tactical-muted">
        Overlay opacity
        <input type="range" min="0.1" max="1" step="0.05" value={opacity} aria-label="Overlay opacity"
          onChange={(e) => { setOpacity(Number(e.target.value)); }} className="w-40 accent-tactical-accent h-1" />
      </label>
      {maskError && <p role="alert" className="text-xs text-tactical-danger">{maskError}</p>}
      {stats ? (
        <>
          <canvas ref={canvasRef} className="w-full rounded border border-tactical-border" />
          <div className="text-[11px] text-tactical-muted">
            {maskName}: {stats.changed.toLocaleString()} / {stats.total.toLocaleString()} px changed
            ({(stats.fraction * 100).toFixed(2)}%) at {stats.w}×{stats.h}. Mask is a model output (cva-otsu/1
            unless evidence.json says otherwise) — overlay is visualization, not ground truth.
          </div>
        </>
      ) : <EmptyState>Load a base image, then the mask PNG. Tint is red-on-image at chosen opacity.</EmptyState>}
    </div>
  );
}

function DetectionBoxes() {
  const base = useObjectUrl();
  const [baseUrl, setBaseUrl] = useState('');
  const [objs, setObjs] = useState(null);
  const [fileName, setFileName] = useState(null);
  const [minScore, setMinScore] = useState(0.25);
  const [dims, setDims] = useState(null);
  const baseSrc = useMediaUrl(base.url || baseUrl);

  const onJson = async (file) => {
    if (!file) return;
    setFileName(file.name);
    try {
      const data = JSON.parse(await file.text());
      const list = data.objects || data.detections || [];
      setObjs(list.map((o) => ({
        class: o.class || o.label || '?',
        score: Number(o.score ?? 0),
        polygon: o.polygon || null,
        box: o.box || null,
      })));
    } catch { setObjs(null); }
  };

  const shown = filterByScoreSafe(objs, minScore);
  return (
    <div className="flex flex-col gap-2">
      <ImgSource label="Base" onFile={base.load} onUrl={setBaseUrl} url={base.name || baseUrl} />
      <label className={`${inputCls} w-auto cursor-pointer`}>
        detections.json… (from detect_objects.py)
        <input type="file" accept="application/json" className="hidden" onChange={(e) => e.target.files[0] && onJson(e.target.files[0])} />
      </label>
      <label className="flex gap-2 items-center text-xs text-tactical-muted">
        Min score
        <input value={minScore} onChange={(e) => setMinScore(Number(e.target.value))} aria-label="Min score"
          className={`${inputCls} w-20`} />
      </label>
      {baseSrc && shown ? (
        <div className="relative w-full">
          <ApiImage src={baseSrc} alt="Base" className="w-full block rounded border border-tactical-border"
            onLoad={(e) => setDims({ w: e.target.naturalWidth, h: e.target.naturalHeight })} />
          {dims && (
            <svg viewBox={`0 0 ${dims.w} ${dims.h}`} className="absolute inset-0 w-full h-full pointer-events-none">
              {shown.map((o, i) => {
                const pts = o.polygon || (o.box ? boxToPoly(o.box, dims) : null);
                if (!pts) return null;
                return (
                  <g key={i}>
                    <polygon points={pts.map((p) => p.join(',')).join(' ')}
                      fill="none" stroke="#f43f5e" strokeWidth={Math.max(1, dims.w / 400)} />
                    <text x={pts[0][0]} y={Math.max(10, pts[0][1] - 4)} fontSize={Math.max(10, dims.w / 60)}
                      fill="#f43f5e">{o.class} {Number(o.score).toFixed(2)}</text>
                  </g>
                );
              })}
            </svg>
          )}
          <div className="text-[11px] text-tactical-muted mt-1">
            {fileName}: showing {shown.length} of {(objs || []).length} boxes at score ≥ {minScore}.
            Boxes are detector outputs with class+score labels — counts, not truth.
          </div>
        </div>
      ) : <EmptyState>Load a base image plus detections.json to draw labeled boxes.</EmptyState>}
    </div>
  );
}

function boxToPoly(box, dims) {
  // axis-aligned fallback when only a box exists: {cx,cy,w,h} in pixels, else normalized
  const s = (box.w <= 2 && box.h <= 2 && dims) ? { w: box.w * dims.w, h: box.h * dims.h, cx: box.cx * dims.w, cy: box.cy * dims.h } : box;
  const x0 = s.cx - s.w / 2;
  const y0 = s.cy - s.h / 2;
  return [[x0, y0], [x0 + s.w, y0], [x0 + s.w, y0 + s.h], [x0, y0 + s.h]];
}

function filterByScoreSafe(objs, minScore) {
  try {
    return filterByScore(objs || [], Number.isFinite(minScore) ? minScore : 0);
  } catch {
    return objs || [];
  }
}

function EvidenceBasis() {
  const [ev, setEv] = useState(null);
  const [fileName, setFileName] = useState(null);
  const onFile = async (file) => {
    if (!file) return;
    setFileName(file.name);
    try {
      setEv(JSON.parse(await file.text()));
    } catch { setEv(null); }
  };
  return (
    <div className="flex flex-col gap-2">
      <label className={`${inputCls} w-auto cursor-pointer`}>
        evidence.json… (from detect_change.py / detect_objects.py)
        <input type="file" accept="application/json" className="hidden" onChange={(e) => e.target.files[0] && onFile(e.target.files[0])} />
      </label>
      {ev ? (
        <div className="text-[11px] text-tactical-text bg-tactical-dark border border-tactical-border rounded p-2">
          <div><strong>{fileName}</strong> — {ev.source_type} / {ev.strength}</div>
          <div className="text-tactical-muted">model {ev.model_id} rev {ev.model_revision} · ingest {ev.ingest_method}</div>
          <div className="text-tactical-muted">parents: {(ev.parent_evidence_ids || []).join(', ') || '—'}</div>
          <div className="text-tactical-muted">sha256: {(ev.sha256 || '').slice(0, 32)}…</div>
          <div className="text-tactical-muted">metrics: {JSON.stringify(ev.metrics || {})}</div>
          {ev.transform_chain && <div className="text-tactical-muted">chain: {ev.transform_chain}</div>}
          {ev.analyst_note && <div className="mt-1">{ev.analyst_note}</div>}
        </div>
      ) : <EmptyState>This is the “based on” answer: model, revision, parents, hash, metrics.</EmptyState>}
    </div>
  );
}

export default function AnalysisOverlays() {
  return (
    <div className="flex flex-col gap-4">
      <div>
        <h4 className="text-xs font-semibold text-tactical-text mb-2">Before / after swipe</h4>
        <BeforeAfter />
      </div>
      <div>
        <h4 className="text-xs font-semibold text-tactical-text mb-2">Change-mask overlay</h4>
        <MaskOverlay />
      </div>
      <div>
        <h4 className="text-xs font-semibold text-tactical-text mb-2">Detection boxes</h4>
        <DetectionBoxes />
      </div>
      <div>
        <h4 className="text-xs font-semibold text-tactical-text mb-2">Evidence basis</h4>
        <EvidenceBasis />
      </div>
      <p className="text-[11px] text-tactical-muted">
        Overlays visualize artifacts; provenance comes from evidence.json. Slider shows before left, after right.
      </p>
    </div>
  );
}
