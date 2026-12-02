import ApiImage from './ApiImage';
import { useState, useEffect } from 'react';
import { X, Printer, Copy, Check, ShieldCheck, Target, MapPin } from '../icons';
import { latLonToMGRS, formatGeodetic } from '../utils/mgrs';
import { getImageUrl } from '../utils/media';

export default function TargetDossierModal({ isOpen, onClose, result, queryStats, weatherData, taskId }) {
    const [copied, setCopied] = useState(false);
    // Lazily generated once per mount so the fallback ID stays stable across re-renders.
    const [missionId] = useState(() => (taskId || 'TASK-' + Math.random().toString(36).substring(2, 9)).toUpperCase());

    useEffect(() => {
        if (!isOpen) return;
        const onKey = (e) => { if (e.key === 'Escape') onClose(); };
        window.addEventListener('keydown', onKey);
        return () => window.removeEventListener('keydown', onKey);
    }, [isOpen, onClose]);

    if (!isOpen || !result) return null;

    const mgrsCoord = latLonToMGRS(result.latitude, result.longitude);
    const geodeticCoord = formatGeodetic(result.latitude, result.longitude);
    const timestamp = new Date().toISOString();
    const modelId = queryStats?.modelId || "ibm-nasa-geospatial/Prithvi-EO-1.0-100M";
    const pipelineRev = queryStats?.modelRevision?.substring(0, 10) || "N/A";

    const handleCopyMarkdown = async () => {
        const reportMd = `
# Retrieval candidate note
**Handling:** unclassified working paper
**Reference:** ${missionId}
**Timestamp (UTC):** ${timestamp}
**Embedding model:** ${modelId} (rev: ${pipelineRev})

---

### 1. Candidate position
* **Terrain class:** ${result.terrainClass}
* **Retrieval score:** ${(result.similarityScore * 100).toFixed(2)}% (similarity, not assessed confidence)
* **MGRS grid:** ${mgrsCoord}
* **Geodetic:** ${geodeticCoord}

---

### 2. Spectral scores
* **Prithvi semantic:** ${((result.vitScore || result.similarityScore) * 100).toFixed(1)}%
* **NDVI:** ${result.ndviScore == null ? 'N/A' : `${(result.ndviScore * 100).toFixed(1)}%`}
* **NDWI:** ${result.ndwiScore == null ? 'N/A' : `${(result.ndwiScore * 100).toFixed(1)}%`}
* **Albedo:** ${result.brightnessScore == null ? 'N/A' : `${(result.brightnessScore * 100).toFixed(1)}%`}

---

### 3. Weather context (Open-Meteo)
* **Temperature:** ${weatherData?.temperature_2m ?? 'N/A'} °C
* **Wind speed:** ${weatherData?.wind_speed_10m ?? 'N/A'} km/h
* **Cloud cover:** ${weatherData?.cloud_cover == null ? 'N/A' : `${weatherData.cloud_cover} %`}
* **Humidity:** ${weatherData?.relative_humidity_2m ?? 'N/A'} %

---

### 4. Analyst note
* Scores are retrieval similarities. Confirm against REAL evidence before citing.
`.trim();

        try {
            await navigator.clipboard.writeText(reportMd);
            setCopied(true);
            setTimeout(() => setCopied(false), 2000);
        } catch {
            setCopied(false);
        }
    };

    const handlePrint = () => {
        window.print();
    };

    return (
        <div className="fixed inset-0 z-50 bg-black/60 flex items-center justify-center p-4" onClick={onClose}>
            <div
                role="dialog"
                aria-modal="true"
                aria-label={`Target dossier: ${result.filename}`}
                onClick={(e) => e.stopPropagation()}
                className="bg-tactical-panel border border-tactical-border rounded max-w-3xl w-full max-h-[90vh] overflow-hidden flex flex-col text-tactical-text"
            >
                {/* Dossier Header */}
                <div className="flex justify-between items-center px-6 py-3 border-b border-tactical-border">
                    <div className="flex items-center gap-2">
                        <ShieldCheck className="w-5 h-5 text-tactical-accent" />
                        <div>
                            <h2 className="text-sm font-semibold text-tactical-text">
                                Target dossier
                            </h2>
                            <p className="text-[11px] text-tactical-muted">Formatting aid — claims must still trace to evidence.</p>
                        </div>
                    </div>
                    <div className="flex items-center gap-2">
                        <button
                            onClick={handleCopyMarkdown}
                            className="hover:bg-black/5 text-tactical-text text-xs px-3 py-1.5 rounded border border-tactical-border flex items-center gap-1.5"
                            title="Copy Markdown briefing"
                        >
                            {copied ? <Check className="w-3.5 h-3.5 text-tactical-accent" /> : <Copy className="w-3.5 h-3.5" />}
                            <span>{copied ? 'Copied' : 'Copy'}</span>
                        </button>
                        <button
                            onClick={handlePrint}
                            className="bg-tactical-accent text-white font-semibold text-xs px-3 py-1.5 rounded flex items-center gap-1.5 hover:opacity-90"
                        >
                            <Printer className="w-3.5 h-3.5" />
                            <span>Print</span>
                        </button>
                        <button
                            onClick={onClose}
                            aria-label="Close dialog"
                            className="p-1 rounded text-tactical-muted hover:text-tactical-text hover:bg-black/5"
                        >
                            <X className="w-5 h-5" />
                        </button>
                    </div>
                </div>

                {/* Dossier Body */}
                <div className="p-6 overflow-y-auto space-y-5 text-xs">
                    {/* Handling Banner */}
                    <div className="border border-tactical-border p-2 rounded text-center text-[11px] font-semibold text-tactical-text">
                        Handling: unclassified working paper · mission {missionId}
                    </div>

                    {/* Grid: Telemetry & Snapshot */}
                    <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                        <div className="md:col-span-1 rounded border border-tactical-border overflow-hidden aspect-square">
                            <ApiImage
                                src={getImageUrl(result.filename)}
                                alt="Target preview"
                                className="w-full h-full object-cover"
                            />
                        </div>
                        <div className="md:col-span-2 p-3 rounded border border-tactical-border space-y-2">
                            <div className="flex justify-between border-b border-tactical-border pb-1">
                                <span className="text-tactical-muted">Terrain class</span>
                                <span className="text-tactical-text font-semibold">{result.terrainClass}</span>
                            </div>
                            <div className="flex justify-between border-b border-tactical-border pb-1">
                                <span className="text-tactical-muted">Match score</span>
                                <span className="text-tactical-text font-semibold">{(result.similarityScore * 100).toFixed(2)}%</span>
                            </div>
                            <div className="flex justify-between border-b border-tactical-border pb-1">
                                <span className="text-tactical-muted">MGRS grid</span>
                                <span className="text-tactical-text font-mono">{mgrsCoord}</span>
                            </div>
                            <div className="flex justify-between border-b border-tactical-border pb-1">
                                <span className="text-tactical-muted">Geodetic (WGS84)</span>
                                <span className="text-tactical-text font-mono">{geodeticCoord}</span>
                            </div>
                            <div className="flex justify-between">
                                <span className="text-tactical-muted">Embedding</span>
                                <span className="text-tactical-text">768-D L2-normalized (Prithvi ViT)</span>
                            </div>
                        </div>
                    </div>

                    {/* Spectral Diagnostics */}
                    <div className="p-4 rounded border border-tactical-border">
                        <h3 className="text-tactical-text font-semibold text-xs mb-3 flex items-center gap-1.5">
                            <Target className="w-3.5 h-3.5" /> Spectral scores
                        </h3>
                        <div className="grid grid-cols-2 md:grid-cols-4 gap-3 text-xs">
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Prithvi semantic</div>
                                <div className="text-base font-semibold text-tactical-text mt-0.5">{((result.vitScore || result.similarityScore) * 100).toFixed(1)}%</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">NDVI</div>
                                <div className="text-base font-semibold text-tactical-text mt-0.5">{result.ndviScore == null ? 'N/A' : `${(result.ndviScore * 100).toFixed(1)}%`}</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">NDWI</div>
                                <div className="text-base font-semibold text-tactical-text mt-0.5">{result.ndwiScore == null ? 'N/A' : `${(result.ndwiScore * 100).toFixed(1)}%`}</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Albedo</div>
                                <div className="text-base font-semibold text-tactical-text mt-0.5">{result.brightnessScore == null ? 'N/A' : `${(result.brightnessScore * 100).toFixed(1)}%`}</div>
                            </div>
                        </div>
                    </div>

                    {/* Meteorological OSINT Section */}
                    <div className="p-4 rounded border border-tactical-border">
                        <h3 className="text-tactical-text font-semibold text-xs mb-3 flex items-center gap-1.5">
                            <MapPin className="w-3.5 h-3.5" /> Weather context (Open-Meteo)
                        </h3>
                        <div className="grid grid-cols-2 md:grid-cols-4 gap-3 text-xs">
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Temperature</div>
                                <div className="text-sm font-semibold text-tactical-text mt-0.5">{weatherData?.temperature_2m ?? 'N/A'} °C</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Wind speed</div>
                                <div className="text-sm font-semibold text-tactical-text mt-0.5">{weatherData?.wind_speed_10m ?? 'N/A'} km/h</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Cloud cover</div>
                                <div className="text-sm font-semibold text-tactical-text mt-0.5">{weatherData?.cloud_cover ?? 'N/A'}{weatherData?.cloud_cover == null ? '' : ' %'}</div>
                            </div>
                            <div className="p-2 rounded border border-tactical-border">
                                <div className="text-tactical-muted text-[11px]">Humidity</div>
                                <div className="text-sm font-semibold text-tactical-text mt-0.5">{weatherData?.relative_humidity_2m ?? 'N/A'} %</div>
                            </div>
                        </div>
                    </div>

                    {/* Analyst note */}
                    <div className="border border-tactical-border p-3 rounded text-xs space-y-1">
                        <div className="text-tactical-text font-semibold">Analyst note</div>
                        <p className="text-tactical-muted leading-relaxed">
                            Retrieved candidate of class <strong className="text-tactical-text">{result.terrainClass}</strong> at
                            the score above. Scores are retrieval similarities, not assessed confidence.
                            Confirm against REAL evidence before citing.
                        </p>
                    </div>
                </div>

                {/* Footer */}
                <div className="p-3 border-t border-tactical-border text-center text-[11px] text-tactical-muted">
                    Retrieval from NASA-IBM Prithvi embeddings · revision {pipelineRev}
                </div>
            </div>
        </div>
    );
}
