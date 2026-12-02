import { ApiEventSource as EventSource } from '../http';
import { apiFetch as fetch } from '../http';
import { useState, useEffect } from 'react';
import { apiClient as axios } from '../http';
import { Play, RotateCcw, Award } from 'lucide-react';
import { getTifUrl } from '../utils/media';

const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

// Small smoke benchmark (n=15, 5 classes x2 + 5 classes x1). NOT statistically
// representative — for quick regression checks only. See /benchmarks plan for full eval.
const EVALUATION_SAMPLES = [
    { tifFile: 'Forest/Forest_10.tif', trueClass: 'Forest' },
    { tifFile: 'Forest/Forest_50.tif', trueClass: 'Forest' },
    { tifFile: 'Highway/Highway_10.tif', trueClass: 'Highway' },
    { tifFile: 'Highway/Highway_50.tif', trueClass: 'Highway' },
    { tifFile: 'Residential/Residential_10.tif', trueClass: 'Residential' },
    { tifFile: 'Residential/Residential_50.tif', trueClass: 'Residential' },
    { tifFile: 'River/River_10.tif', trueClass: 'River' },
    { tifFile: 'River/River_50.tif', trueClass: 'River' },
    { tifFile: 'SeaLake/SeaLake_10.tif', trueClass: 'SeaLake' },
    { tifFile: 'SeaLake/SeaLake_50.tif', trueClass: 'SeaLake' },
    { tifFile: 'AnnualCrop/AnnualCrop_10.tif', trueClass: 'AnnualCrop' },
    { tifFile: 'Industrial/Industrial_10.tif', trueClass: 'Industrial' },
    { tifFile: 'Pasture/Pasture_10.tif', trueClass: 'Pasture' },
    { tifFile: 'PermanentCrop/PermanentCrop_10.tif', trueClass: 'PermanentCrop' },
    { tifFile: 'HerbaceousVegetation/HerbaceousVegetation_10.tif', trueClass: 'HerbaceousVegetation' },
];

export default function EvaluationDashboard({ onBack }) {
    const [evalStatus, setEvalStatus] = useState('IDLE');
    const [progress, setProgress] = useState(0);
    const [metricsMap, setMetricsMap] = useState({});
    const [, setConfusionMatrix] = useState({});
    const [logs, setLogs] = useState([]);
    const [history, setHistory] = useState([]);

    const fetchHistory = async () => {
        try {
            const res = await axios.get(`${API_BASE}/evaluations/history?page=0&size=50`);
            setHistory(Array.isArray(res.data) ? res.data : (res.data.content || []));
        } catch (err) {
            console.error("Failed to fetch evaluation history:", err);
        }
    };

    useEffect(() => {
        // Fetch-on-mount is intentional: load persisted benchmark runs once.
        const load = async () => {
            try {
                const res = await axios.get(`${API_BASE}/evaluations/history?page=0&size=50`);
                setHistory(Array.isArray(res.data) ? res.data : (res.data.content || []));
            } catch (err) {
                console.error("Failed to fetch evaluation history:", err);
            }
        };
        load();
    }, []);

    const addLog = (msg) => setLogs(prev => [...prev, msg]);

    const runEvaluation = async () => {
        setEvalStatus('RUNNING');
        setProgress(0);
        setLogs([]);
        setMetricsMap({});
        setConfusionMatrix({});

        const modes = ['PRITHVI_ONLY', 'SPECTRAL_ONLY', 'HYBRID'];
        const resultsMap = {};
        const matricesByMode = {};
        let localMatrix;

        const totalRuns = EVALUATION_SAMPLES.length * modes.length;
        let currentRun = 0;

        for (const mode of modes) {
            addLog(`[BENCHMARK] Starting evaluation for retrieval mode: ${mode}...`);
            localMatrix = {};
            let top1 = 0, top3 = 0, top5 = 0;
            let mrrSum = 0;
            let latencies = [];
            let completed = 0;
            const queryResults = [];

            for (let i = 0; i < EVALUATION_SAMPLES.length; i++) {
                const sample = EVALUATION_SAMPLES[i];

                try {
                    const tifRes = await fetch(getTifUrl(sample.tifFile));
                    if (!tifRes.ok) {
                        currentRun++; setProgress((currentRun / totalRuns) * 100); continue;
                    }
                    const blob = await tifRes.blob();
                    const tifFileName = sample.tifFile.split('/')[1];
                    const file = new File([blob], tifFileName, { type: 'image/tiff' });

                    const startTime = performance.now();

                    const formData = new FormData();
                    formData.append('file', file);
                    formData.append('topK', 5);
                    formData.append('threshold', 0);
                    formData.append('searchMode', mode);
                    formData.append('vitWeight', 0.70);
                    formData.append('ndviWeight', 0.15);
                    formData.append('ndwiWeight', 0.10);
                    formData.append('brightnessWeight', 0.05);
                    formData.append('excludeFilename', sample.tifFile.replace(/\.tiff?$/i, '.png'));

                    const response = await axios.post(`${API_BASE}/upload`, formData, {
                        headers: { 'Content-Type': 'multipart/form-data' }
                    });

                    const taskId = response.data.task_id;

                    const results = await new Promise((resolve, reject) => {
                        const eventSource = new EventSource(`${API_BASE}/stream/${taskId}`);
                        const timeout = setTimeout(() => {
                            eventSource.close();
                            reject(new Error("Timeout waiting for task completion"));
                        }, 120000);

                        eventSource.addEventListener('status', (e) => {
                            try {
                                const data = JSON.parse(e.data);
                                if (data.status === 'COMPLETED') {
                                    clearTimeout(timeout);
                                    eventSource.close();
                                    resolve(data.results || []);
                                } else if (data.status === 'ERROR' || data.status === 'FAILED') {
                                    clearTimeout(timeout);
                                    eventSource.close();
                                    reject(new Error(data.error || "Processing failed"));
                                }
                            } catch {
                                // ignore intermediate streaming chunks
                            }
                        });

                        eventSource.onerror = () => {
                            clearTimeout(timeout);
                            eventSource.close();
                            reject(new Error("SSE Stream Error"));
                        };
                    });

                    const duration = performance.now() - startTime;
                    latencies.push(duration);
                    completed++;

                    const topClasses = results.slice(0, 5).map(r => r.terrainClass);
                    const isTop1 = topClasses[0] === sample.trueClass;
                    const isTop3 = topClasses.slice(0, 3).includes(sample.trueClass);
                    const isTop5 = topClasses.includes(sample.trueClass);

                    if (isTop1) top1++;
                    if (isTop3) top3++;
                    if (isTop5) top5++;

                    const rank = topClasses.indexOf(sample.trueClass);
                    if (rank !== -1) {
                        mrrSum += 1.0 / (rank + 1);
                    }

                    if (!localMatrix[sample.trueClass]) localMatrix[sample.trueClass] = {};
                    const pred = topClasses[0] || 'Unknown';
                    localMatrix[sample.trueClass][pred] = (localMatrix[sample.trueClass][pred] || 0) + 1;

                    queryResults.push({
                        queryFilename: sample.tifFile,
                        queryClass: sample.trueClass,
                        predictedClass: pred,
                        isCorrectTop1: isTop1,
                        latencyMs: duration
                    });

                    addLog(`[${mode}] Sample ${sample.tifFile} -> True: ${sample.trueClass} | Pred: ${pred} (${duration.toFixed(0)}ms)`);

                } catch (err) {
                    addLog(`[ERROR] Failed evaluating sample ${sample.tifFile}: ${err.message}`);
                }

                currentRun++;
                setProgress((currentRun / totalRuns) * 100);
            }

            const avgLatency = latencies.length > 0 ? latencies.reduce((a,b)=>a+b, 0) / latencies.length : 0;
            const sorted = [...latencies].sort((a,b)=>a-b);
            const pct = (p) => sorted.length ? sorted[Math.min(sorted.length-1, Math.floor(p*sorted.length))] : 0;
            const p50 = pct(0.5), p95 = pct(0.95);
            const denom = EVALUATION_SAMPLES.length;
            // Honest denominator: failures count as misses, not survivors-only
            const top1Acc = top1 / denom;
            const top3Acc = top3 / denom;
            const top5Acc = top5 / denom;
            const mrrVal = mrrSum / denom;

            resultsMap[mode] = {
                top1: top1Acc,
                top3: top3Acc,
                top5: top5Acc,
                mrr: mrrVal,
                avgLatency: avgLatency,
                p50: p50,
                p95: p95,
                completed: completed,
                total: denom
            };
            matricesByMode[mode] = { ...localMatrix };

            if (completed === 0) {
                addLog(`[ERROR] ${mode} produced no valid completed queries; run was not persisted.`);
                continue;
            }

            // Persist measured fixture scores; failed queries remain in the denominator.
            try {
                const runPayload = {
                    mode: mode,
                    modelId: 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
                    datasetVersion: 'EuroSAT-MS-smoke-15-LOO',
                    top1Accuracy: top1Acc,
                    top3Accuracy: top3Acc,
                    top5Accuracy: top5Acc,
                    mrr: mrrVal,
                    averageLatencyMs: avgLatency
                };
                const saveRunRes = await axios.post(`${API_BASE}/evaluations/run`, runPayload);
                const runId = saveRunRes.data.runId;

                const resultsPayload = queryResults.map(q => ({
                    runId: runId,
                    queryFilename: q.queryFilename,
                    queryClass: q.queryClass,
                    predictedClass: q.predictedClass,
                    isCorrectTop1: q.isCorrectTop1,
                    latencyMs: q.latencyMs
                }));
                await axios.post(`${API_BASE}/evaluations/results`, resultsPayload);
            } catch (err) {
                console.error("Failed saving evaluation run to database:", err);
            }
        }

        setMetricsMap(resultsMap);
        // Show HYBRID matrix by default; per-mode matrices kept for Phase 3 confusion UI
        setConfusionMatrix(matricesByMode['HYBRID'] || {});
        setEvalStatus(Object.values(resultsMap).some(result => result.completed > 0) ? 'COMPLETED' : 'ERROR');
        fetchHistory();
    };

    return (
        <div className="w-full max-w-6xl mx-auto flex flex-col gap-4 pb-12">
            {/* Header */}
            <div className="flex flex-col xl:flex-row justify-between items-start xl:items-center gap-4 bg-tactical-panel p-4 rounded border border-tactical-border">
                <div>
                    <h2 className="text-base font-semibold text-tactical-text flex items-center gap-2">
                        <Award className="w-5 h-5 text-tactical-accent" aria-hidden="true" />
                        Evaluation benchmark
                    </h2>
                    <p className="text-xs text-tactical-muted mt-1">
                        Leave-one-out EuroSAT smoke benchmark · 15 fixed queries · p50/p95
                    </p>
                    <p className="text-xs text-tactical-muted mt-2">
                        The query image is excluded from retrieval. No geographic holdout is performed;
                        nearby or related patches may remain. These results measure this small fixture only.
                    </p>
                </div>
                <div className="flex flex-wrap shrink-0 gap-2">
                    <button onClick={onBack} className="px-4 py-2 text-[13px] border border-tactical-border rounded text-tactical-text hover:bg-black/5">
                        ← Back to search
                    </button>
                    <button
                        onClick={runEvaluation}
                        disabled={evalStatus === 'RUNNING'}
                        className="px-4 py-2 text-[13px] bg-tactical-accent text-white font-semibold hover:opacity-90 rounded flex items-center gap-2 disabled:opacity-50"
                    >
                        {evalStatus === 'RUNNING' ? <RotateCcw className="w-4 h-4 animate-spin" /> : <Play className="w-4 h-4" />}
                        {evalStatus === 'RUNNING' ? 'Running…' : 'Run benchmark'}
                    </button>
                </div>
            </div>

            {evalStatus === 'ERROR' && <p role="alert" className="text-sm text-tactical-danger">No benchmark queries completed. Check the backend, sample imagery and worker connection, then retry.</p>}
            {/* Progress Bar */}
            {evalStatus === 'RUNNING' && (
                <div className="w-full bg-tactical-panel p-4 rounded border border-tactical-border flex flex-col gap-2" role="status">
                    <div className="flex justify-between text-xs text-tactical-muted">
                        <span>Benchmark progress</span>
                        <span className="text-tactical-text font-semibold">{progress.toFixed(1)}%</span>
                    </div>
                    <div className="w-full bg-tactical-dark h-2 rounded-full overflow-hidden">
                        <div className="h-full bg-tactical-accent" style={{ width: `${progress}%` }}></div>
                    </div>
                </div>
            )}

            {/* Comparative Mode Cards */}
            <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                {['PRITHVI_ONLY', 'SPECTRAL_ONLY', 'HYBRID'].map(mode => {
                    const data = metricsMap[mode];
                    return (
                        <div key={mode} className="bg-tactical-panel border border-tactical-border p-4 rounded flex flex-col gap-3">
                            <div className="flex justify-between items-center border-b border-tactical-border pb-2">
                                <span className="text-[13px] font-semibold text-tactical-text">{mode.replace(/_/g, ' ').toLowerCase()}</span>
                                <span className="text-[11px] text-tactical-muted">{data ? `${data.completed}/${data.total} ok` : 'Awaiting run'}</span>
                            </div>
                            <div className="grid grid-cols-2 gap-3 text-xs">
                                <div className="border border-tactical-border p-3 rounded">
                                    <span className="text-[11px] text-tactical-muted block">Top-1</span>
                                    <span className="text-lg font-semibold text-tactical-text">{data ? `${(data.top1 * 100).toFixed(1)}%` : '--'}</span>
                                </div>
                                <div className="border border-tactical-border p-3 rounded">
                                    <span className="text-[11px] text-tactical-muted block">Top-5</span>
                                    <span className="text-lg font-semibold text-tactical-text">{data ? `${(data.top5 * 100).toFixed(1)}%` : '--'}</span>
                                </div>
                                <div className="border border-tactical-border p-3 rounded">
                                    <span className="text-[11px] text-tactical-muted block">MRR</span>
                                    <span className="text-lg font-semibold text-tactical-text">{data ? data.mrr.toFixed(3) : '--'}</span>
                                </div>
                                <div className="border border-tactical-border p-3 rounded">
                                    <span className="text-[11px] text-tactical-muted block">p50 / p95</span>
                                    <span className="text-lg font-semibold text-tactical-text">{data ? `${(data.p50||data.avgLatency).toFixed(0)}/${(data.p95||data.avgLatency).toFixed(0)}ms` : '--'}</span>
                                </div>
                            </div>
                        </div>
                    );
                })}
            </div>

            {/* Benchmark Logs Terminal */}
            <div className="bg-tactical-panel border border-tactical-border p-4 rounded flex flex-col gap-2">
                <span className="text-xs font-semibold text-tactical-text">Run log</span>
                <div className="h-44 overflow-y-auto text-[11px] font-mono leading-relaxed space-y-1 p-2 border border-tactical-border rounded">
                    {logs.length === 0 ? (
                        <span className="text-tactical-muted italic">Run the benchmark to compare retrieval modes.</span>
                    ) : (
                        logs.map((l, i) => <div key={i} className="text-tactical-text">{l}</div>)
                    )}
                </div>
            </div>

            {/* Historical Benchmark Runs Table */}
            <div className="bg-tactical-panel border border-tactical-border p-4 rounded flex flex-col gap-3">
                <span className="text-[13px] font-semibold text-tactical-text">Past runs</span>
                <div className="overflow-x-auto">
                    <table className="w-full text-left text-[13px] border-collapse">
                        <thead>
                            <tr className="border-b border-tactical-border text-tactical-muted text-[11px]">
                                <th scope="col" className="py-2 pr-3 font-medium">Timestamp</th>
                                <th scope="col" className="py-2 pr-3 font-medium">Mode</th>
                                <th scope="col" className="py-2 pr-3 font-medium">Model</th>
                                <th scope="col" className="py-2 pr-3 font-medium text-right">Top-1</th>
                                <th scope="col" className="py-2 pr-3 font-medium text-right">Top-5</th>
                                <th scope="col" className="py-2 pr-3 font-medium text-right">MRR</th>
                                <th scope="col" className="py-2 font-medium text-right">Avg latency</th>
                            </tr>
                        </thead>
                        <tbody>
                            {history.slice(0, 10).map((h, idx) => (
                                <tr key={h.id || idx} className="border-b border-tactical-border">
                                    <td className="py-2 pr-3 text-tactical-muted">{h.runDate ? new Date(h.runDate).toLocaleString() : '--'}</td>
                                    <td className="py-2 pr-3 font-medium text-tactical-text">{h.mode || '--'}</td>
                                    <td className="py-2 pr-3 text-tactical-muted font-mono text-[11px]">{h.modelId || 'Prithvi-EO-1.0-100M'}</td>
                                    <td className="py-2 pr-3 text-right text-tactical-text">{h.top1Accuracy != null ? `${(h.top1Accuracy * 100).toFixed(1)}%` : '--'}</td>
                                    <td className="py-2 pr-3 text-right text-tactical-text">{h.top5Accuracy != null ? `${(h.top5Accuracy * 100).toFixed(1)}%` : '--'}</td>
                                    <td className="py-2 pr-3 text-right text-tactical-text">{h.mrr != null ? Number(h.mrr).toFixed(3) : '--'}</td>
                                    <td className="py-2 text-right text-tactical-text">{h.averageLatencyMs != null ? `${Number(h.averageLatencyMs).toFixed(0)}ms` : '--'}</td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
            </div>
        </div>
    );
}
