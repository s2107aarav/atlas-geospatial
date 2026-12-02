import { apiFetch as fetch } from '../http';
import { useState, useEffect } from 'react';
import FalseColorViewer from './FalseColorViewer';
import SpectralProfileInspector from './SpectralProfileInspector';
import TargetDossierModal from './TargetDossierModal';
import SwipeCompareModal from './SwipeCompareModal';
import { latLonToMGRS, formatGeodetic } from '../utils/mgrs';
import { getImageUrl } from '../utils/media';
import { FileText, Split, ShieldCheck } from '../icons';

function ProgressBar({ label, score, colorClass }) {
    return (
        <div className="flex flex-col gap-1 w-full mt-1">
            <div className="flex justify-between text-[11px]">
                <span className="text-tactical-muted">{label}</span>
                <span className={`font-semibold ${colorClass.replace('bg-', 'text-')}`}>{(score * 100).toFixed(1)}%</span>
            </div>
            <div className="w-full bg-tactical-dark h-1 rounded-full overflow-hidden">
                <div className={`h-full ${colorClass}`} style={{ width: `${Math.min(Math.max(score * 100, 0), 100)}%` }}></div>
            </div>
        </div>
    );
}

export default function ExplainabilityPanel({ queryStats, result, taskId, queryImgSrc }) {
    const [weatherData, setWeatherData] = useState(null);
    const [weatherError, setWeatherError] = useState(false);
    const [isDossierOpen, setIsDossierOpen] = useState(false);
    const [isSwipeOpen, setIsSwipeOpen] = useState(false);

    // Clear stale weather as soon as a new target is selected. Conditional
    // render-phase setState for prev-prop comparison is the documented React
    // pattern; the refetch effect below depends on [result] and fills it back.
    const [prevResult, setPrevResult] = useState(result);
    if (prevResult !== result) {
        setPrevResult(result);
        setWeatherData(null);
        setWeatherError(false);
    }

    useEffect(() => {
        if (!result) return;
        const ctrl = new AbortController();
        fetch(`https://api.open-meteo.com/v1/forecast?latitude=${result.latitude}&longitude=${result.longitude}&current=temperature_2m,wind_speed_10m,cloud_cover,relative_humidity_2m`, { signal: ctrl.signal })
            .then(res => {
                if (!res.ok) throw new Error("Weather service status " + res.status);
                return res.json();
            })
            .then(data => {
                if (data && data.current) {
                    setWeatherData(data.current);
                } else {
                    setWeatherError(true);
                }
            })
            .catch(err => {
                if (err.name === 'AbortError') return;
                console.warn("Weather fetch failed:", err);
                setWeatherError(true);
            });
        return () => ctrl.abort();
    }, [result]);

    if (!result) return null;

    const mgrs = latLonToMGRS(result.latitude, result.longitude);
    const geodetic = formatGeodetic(result.latitude, result.longitude);

    const targetImgSrc = getImageUrl(result.filename);

    const modelId = queryStats?.modelId || "ibm-nasa-geospatial/Prithvi-EO-1.0-100M";
    const modelClass = queryStats?.modelClass || "OfficialPrithviFeatures";
    const bandConfiguration = queryStats?.bandConfiguration || "B02, B03, B04, B8A, B11, B12";
    const embeddingDim = queryStats?.embeddingDimension || 768;

    return (
        <div className="w-full border-t border-tactical-border pt-4 flex flex-col gap-4">
            {/* Provenance & action ribbon */}
            <div className="flex justify-between items-center px-1 py-1 text-[11px] text-tactical-muted flex-wrap gap-3">
                <div className="flex min-w-0 max-w-full flex-wrap items-center gap-x-2 gap-y-1 font-mono [overflow-wrap:anywhere]">
                    <ShieldCheck className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
                    <span>{modelId}</span>
                    <span aria-hidden="true">·</span>
                    <span>{modelClass}</span>
                    <span aria-hidden="true">·</span>
                    <span>{bandConfiguration}</span>
                    <span aria-hidden="true">·</span>
                    <span>{embeddingDim}-D</span>
                </div>

                <div className="flex items-center gap-2">
                    <button
                        onClick={() => setIsSwipeOpen(true)}
                        className="border border-tactical-border rounded px-2.5 py-1 flex items-center gap-1.5 text-xs text-tactical-text hover:border-tactical-accent"
                    >
                        <Split className="w-3 h-3 text-tactical-accent" aria-hidden="true" />
                        <span>Compare</span>
                    </button>
                    <button
                        onClick={() => setIsDossierOpen(true)}
                        className="bg-tactical-accent text-white font-semibold px-2.5 py-1 rounded flex items-center gap-1.5 hover:opacity-90 text-xs"
                    >
                        <FileText className="w-3 h-3" aria-hidden="true" />
                        <span>Dossier</span>
                    </button>
                </div>
            </div>

            {/* 4-Column Intelligence Matrix */}
            <div className="grid grid-cols-1 md:grid-cols-4 gap-4 items-stretch">
                {/* Column 1: False-Color Multi-Band Viewer */}
                <div className="flex flex-col gap-2 h-full">
                    <div className="flex justify-between items-center h-4">
                        <span className="text-[11px] text-tactical-muted font-medium">RGB &amp; false-color preview</span>
                        <span className="text-[11px] text-tactical-muted">4 RGB canvas modes</span>
                    </div>
                    <FalseColorViewer imageSrc={targetImgSrc} alt={result.filename} />
                    <div className="text-xs mt-1 space-y-0.5">
                        <div className="flex justify-between"><span className="text-tactical-muted">Terrain class</span><span className="text-tactical-text font-semibold">{result.terrainClass}</span></div>
                        <div className="flex justify-between"><span className="text-tactical-muted">Match score</span><span className="text-tactical-text font-semibold">{(result.similarityScore * 100).toFixed(2)}%</span></div>
                    </div>
                </div>

                {/* Column 2: Score Breakdown */}
                <div className="flex flex-col gap-2 h-full">
                    <span className="text-[11px] text-tactical-muted font-medium h-4">Score breakdown</span>
                    <div className="border border-tactical-border rounded p-3 text-xs flex-grow flex flex-col justify-around min-h-[8rem]">
                        <ProgressBar label="Prithvi vector" score={result.vitScore != null ? result.vitScore : (result.similarityScore || 0)} colorClass="bg-tactical-accent" />
                        <ProgressBar label="NDVI" score={result.ndviScore != null ? result.ndviScore : 0} colorClass="bg-tactical-success" />
                        <ProgressBar label="NDWI" score={result.ndwiScore != null ? result.ndwiScore : 0} colorClass="bg-tactical-accent" />
                        <ProgressBar label="Albedo" score={result.brightnessScore != null ? result.brightnessScore : 0} colorClass="bg-tactical-warning" />
                    </div>
                    <div className="text-[11px] text-tactical-muted">
                        MGRS: <strong className="text-tactical-text font-mono">{mgrs}</strong>
                    </div>
                    <div className="text-[11px] text-tactical-muted leading-snug border-t border-tactical-border pt-1 font-mono">
                        Provenance: {(queryStats?.modelId || 'prithvi-1.0-100M').split('/').pop()} · rev {(queryStats?.modelRevision || 'N/A').slice(0,7)} · {(queryStats?.bandConfiguration || 'B02, B03, B04, B8A, B11, B12')} · pool mean(768) · {queryStats?.isPretrained===false?'random-weights':'pretrained'}
                    </div>
                </div>

                {/* Column 3: Weather */}
                <div className="flex flex-col gap-2 h-full">
                    <div className="flex justify-between items-center h-4">
                        <span className="text-[11px] text-tactical-muted font-medium">Weather context</span>
                        {weatherData && <span className="text-[11px] text-tactical-success">Live</span>}
                    </div>
                    <div className="border border-tactical-border rounded p-3 text-xs flex-grow flex flex-col justify-center gap-2 min-h-[8rem]">
                        {weatherData ? (
                            <>
                                <div className="flex justify-between border-b border-tactical-border pb-1">
                                    <span className="text-tactical-muted">Temperature</span>
                                    <span className="text-tactical-text font-semibold">{weatherData.temperature_2m}°C</span>
                                </div>
                                <div className="flex justify-between border-b border-tactical-border pb-1">
                                    <span className="text-tactical-muted">Wind</span>
                                    <span className="text-tactical-text font-semibold">{weatherData.wind_speed_10m} km/h</span>
                                </div>
                                <div className="flex justify-between border-b border-tactical-border pb-1">
                                    <span className="text-tactical-muted">Cloud cover</span>
                                    <span className="text-tactical-text font-semibold">{weatherData.cloud_cover}%</span>
                                </div>
                                <div className="flex justify-between">
                                    <span className="text-tactical-muted">Humidity</span>
                                    <span className="text-tactical-text font-semibold">{weatherData.relative_humidity_2m}%</span>
                                </div>
                            </>
                        ) : weatherError ? (
                            <div className="text-center text-tactical-muted text-xs">Weather unavailable for these coordinates</div>
                        ) : (
                            <div className="text-center text-tactical-muted text-xs" role="status">Loading weather…</div>
                        )}
                    </div>
                    <div className="text-[11px] text-tactical-muted">
                        Geodetic: <strong className="text-tactical-text font-mono">{geodetic}</strong>
                    </div>
                </div>

                {/* Column 4: 6-Band Spectral Response Signature */}
                <div className="flex flex-col gap-2 h-full">
                    <span className="text-[11px] text-tactical-muted font-medium h-4">Spectral signature (B02, B03, B04, B8A, B11, B12)</span>
                    <SpectralProfileInspector result={result} queryStats={queryStats} />
                </div>
            </div>

            {/* Modals */}
            <TargetDossierModal
                isOpen={isDossierOpen}
                onClose={() => setIsDossierOpen(false)}
                result={result}
                queryStats={queryStats}
                weatherData={weatherData}
                taskId={taskId}
            />

            <SwipeCompareModal
                isOpen={isSwipeOpen}
                onClose={() => setIsSwipeOpen(false)}
                queryImgSrc={queryImgSrc}
                taskId={taskId}
                targetResult={result}
            />
        </div>
    );
}
