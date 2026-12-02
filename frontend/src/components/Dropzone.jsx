import { useEffect, useState } from 'react';
import { UploadCloud, FileText, ShieldCheck } from '../icons';
import { apiFetch as fetch, API_BASE } from '../http';
import ApiImage from './ApiImage';

const SAMPLES = [
  { name: 'Forest', category: 'Forest', file: 'Forest_1.tif', color: '#788b5b' },
  { name: 'River', category: 'River', file: 'River_1.tif', color: '#8baab0' },
  { name: 'Annual crop', category: 'AnnualCrop', file: 'AnnualCrop_1.tif', color: '#bcba7b' },
  { name: 'Highway', category: 'Highway', file: 'Highway_1.tif', color: '#a8aaa0' },
  { name: 'Industrial', category: 'Industrial', file: 'Industrial_1.tif', color: '#b39c87' },
  { name: 'Residential', category: 'Residential', file: 'Residential_1.tif', color: '#bcaaa0' },
  { name: 'Sea / lake', category: 'SeaLake', file: 'SeaLake_1.tif', color: '#7197a2' },
];
const PAGE_SIZE = 8;
const CLASSES = [
  ['AnnualCrop', 'Annual crop'], ['Forest', 'Forest'], ['HerbaceousVegetation', 'Herbaceous vegetation'],
  ['Highway', 'Highway'], ['Industrial', 'Industrial'], ['Pasture', 'Pasture'],
  ['PermanentCrop', 'Permanent crop'], ['Residential', 'Residential'], ['River', 'River'], ['SeaLake', 'Sea / lake'],
];

export default function Dropzone({ onUpload, compact = false }) {
  const [dragActive, setDragActive] = useState(false);
  const [loadingSample, setLoadingSample] = useState(null);
  const [rejected, setRejected] = useState(null);
  const [catalogQuery, setCatalogQuery] = useState('');
  const [catalogClass, setCatalogClass] = useState('');
  const [catalogOffset, setCatalogOffset] = useState(0);
  const [catalog, setCatalog] = useState({ results: [], total: 0 });
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState(null);

  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(async () => {
      setCatalogLoading(true);
      setCatalogError(null);
      try {
        const params = new URLSearchParams({
          q: catalogQuery.trim(), category: catalogClass,
          limit: String(PAGE_SIZE), offset: String(catalogOffset),
        });
        const response = await fetch(`${API_BASE}/eurosat/scenes?${params}`, { signal: controller.signal });
        if (!response.ok) throw new Error(`Catalog unavailable (${response.status})`);
        const data = await response.json();
        if (!controller.signal.aborted) {
          setCatalog({ results: Array.isArray(data.results) ? data.results : [], total: Number(data.total) || 0 });
        }
      } catch {
        if (!controller.signal.aborted) {
          setCatalog({ results: [], total: 0 });
          setCatalogError('The EuroSAT catalog is unavailable. Check that the local backend is running.');
        }
      } finally {
        if (!controller.signal.aborted) setCatalogLoading(false);
      }
    }, 180);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [catalogQuery, catalogClass, catalogOffset]);

  const acceptFiles = files => {
    const accepted = [];
    const errors = [];
    Array.from(files).slice(0, 3).forEach(file => {
      if (!/\.(tiff?|zip)$/i.test(file.name || '')) errors.push(`${file.name}: choose a GeoTIFF or ZIP file.`);
      else if (!file.size) errors.push(`${file.name}: this file is empty.`);
      else if (file.size > 100 * 1024 * 1024) errors.push(`${file.name}: exceeds the 100 MB limit.`);
      else accepted.push(file);
    });
    if (files.length > 3) errors.push('Up to three scenes can be added at a time.');
    setRejected(errors.length ? errors.join(' ') : null);
    accepted.forEach(file => onUpload(file));
  };
  const handleSceneClick = async (category, filename, label = filename) => {
    setLoadingSample(`${category}/${filename}`);
    setRejected(null);
    try {
      const response = await fetch(`${API_BASE}/tif/${encodeURIComponent(category)}/${encodeURIComponent(filename)}`);
      if (!response.ok) throw new Error(`Scene unavailable (${response.status})`);
      const blob = await response.blob();
      if (!blob.size) throw new Error('The scene file is empty');
      onUpload(new File([blob], filename, { type: 'image/tiff' }));
    } catch { setRejected(`Could not load ${label}. Check that the backend is running and the EuroSAT dataset is available.`); }
    finally { setLoadingSample(null); }
  };
  return <section className="upload-card">
    {!compact && <div className="upload-section-title"><span className="section-icon"><FileText size={17}/></span><div><h2>Start with a scene</h2><p>Your next discovery begins with a single image.</p></div></div>}
    <div className={`upload-area ${dragActive ? 'is-dragging' : ''}`} onDragEnter={e => {e.preventDefault(); setDragActive(true);}} onDragOver={e => e.preventDefault()} onDragLeave={e => {if (!e.currentTarget.contains(e.relatedTarget)) setDragActive(false);}} onDrop={e => {e.preventDefault(); setDragActive(false); acceptFiles(e.dataTransfer.files);}}>
      <input type="file" multiple accept=".tif,.tiff,.zip" aria-label="GeoTIFF or ZIP file to upload" onChange={e => {acceptFiles(e.target.files); e.target.value = '';}}/>
      <span className="upload-glyph" aria-hidden="true"><UploadCloud size={20} strokeWidth={1.5}/></span><h3>{compact ? 'Add a new scene' : <>Drop your imagery here, or <span>browse files</span></>}</h3><p>GeoTIFF or ZIP · Up to 100 MB per file · 3 scenes at a time</p>
    </div>
    {rejected && <p className="upload-error" role="alert">{rejected}</p>}
    {!compact && <>
      <div className="sample-heading">Or explore a sample scene <span>Quick picks</span></div>
      <div className="sample-grid">{SAMPLES.map(sample => <button key={sample.name} type="button" disabled={loadingSample !== null} onClick={() => handleSceneClick(sample.category, sample.file, sample.name)}><span className="sample-swatch" style={{background: sample.color}} aria-hidden="true"/>{sample.name}</button>)}</div>
      <div className="eurosat-browser">
        <div className="sample-heading">Browse the EuroSAT collection <span>{catalog.total.toLocaleString()} scenes</span></div>
        <div className="eurosat-browser-controls">
          <input aria-label="Search all EuroSAT images" value={catalogQuery} onChange={event => { setCatalogQuery(event.target.value); setCatalogOffset(0); }} placeholder="Search all 27,000 images by filename or class" />
          <select aria-label="Filter EuroSAT images by class" value={catalogClass} onChange={event => { setCatalogClass(event.target.value); setCatalogOffset(0); }}>
            <option value="">All classes</option>
            {CLASSES.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </div>
        {catalogLoading && <p className="catalog-message" role="status">Finding scenes…</p>}
        {catalogError && <p className="catalog-message catalog-error" role="alert">{catalogError}</p>}
        {!catalogLoading && !catalogError && catalog.results.length > 0 && <div className="scene-catalog-list">
          {catalog.results.map(scene => {
            const imageName = scene.filename.replace(/\.tiff?$/i, '.png');
            const key = `${scene.category}/${scene.filename}`;
            return <button className="scene-catalog-row" key={key} type="button" disabled={loadingSample !== null} onClick={() => handleSceneClick(scene.category, scene.filename, key)}>
              <ApiImage src={`${API_BASE}/image/${encodeURIComponent(scene.category)}/${encodeURIComponent(imageName)}`} alt="" loading="lazy" />
              <span><strong>{scene.filename}</strong><small>{CLASSES.find(([value]) => value === scene.category)?.[1] || scene.category}</small></span>
              <span className="catalog-action">{loadingSample === key ? 'Loading…' : 'Use scene'}</span>
            </button>;
          })}
        </div>}
        {!catalogLoading && !catalogError && catalog.total === 0 && <p className="catalog-message">No scenes match this search.</p>}
        <div className="catalog-pagination">
          <span>{catalog.total ? `${catalogOffset + 1}–${Math.min(catalogOffset + PAGE_SIZE, catalog.total)} of ${catalog.total.toLocaleString()}` : ' '}</span>
          <div><button type="button" disabled={catalogOffset === 0 || catalogLoading} onClick={() => setCatalogOffset(Math.max(0, catalogOffset - PAGE_SIZE))}>Previous</button><button type="button" disabled={catalogOffset + PAGE_SIZE >= catalog.total || catalogLoading} onClick={() => setCatalogOffset(catalogOffset + PAGE_SIZE)}>Next</button></div>
        </div>
      </div>
      {loadingSample && <p className="upload-status" role="status">Loading {loadingSample}…</p>}
      <div className="upload-footer"><span><ShieldCheck size={11}/> Original imagery, traceable results</span><span>Sample map coordinates are synthetic</span></div>
    </>}
  </section>;
}
