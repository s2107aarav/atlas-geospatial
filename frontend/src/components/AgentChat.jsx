import ApiImage from './ApiImage';
import { apiFetch as fetch } from '../http';
import { useState, useRef, useEffect } from 'react';
import {
    Send, X, Command, Sparkles, AlertCircle,
    RotateCcw, Maximize2, Play
} from '../icons';
import { getTifUrl, getImageUrl } from '../utils/media';
import { Badge } from './ui';

const SAMPLE_TIFF_MAP = {
    "Forest": "Forest/Forest_1.tif",
    "Highway": "Highway/Highway_1.tif",
    "Industrial": "Industrial/Industrial_1.tif",
    "River": "River/River_1.tif",
    "Residential": "Residential/Residential_1.tif",
    "SeaLake": "SeaLake/SeaLake_1.tif",
    "AnnualCrop": "AnnualCrop/AnnualCrop_1.tif",
    "Pasture": "Pasture/Pasture_1.tif",
    "HerbaceousVegetation": "HerbaceousVegetation/HerbaceousVegetation_1.tif",
    "PermanentCrop": "PermanentCrop/PermanentCrop_1.tif"
};

const QUICK_SUGGESTIONS = [
    { label: "Forests in Germany", query: "Find high NDVI forests in Germany" },
    { label: "Rivers in France", query: "Locate river networks near France with high NDWI" },
    { label: "Industrial in Ruhr", query: "Scan for industrial complexes in Germany" },
    { label: "Agriculture in Italy", query: "Find crop farmlands in Italy" },
    { label: "Model telemetry", query: "System status and foundation model diagnostic" },
    { label: "Spectral physics", query: "Explain Sentinel-2 spectral bands and NDVI mechanics" }
];

export default function AgentChat({ onLaunchSearch, initialOpen = false, initialMessages = null }) {
    const [isOpen, setIsOpen] = useState(initialOpen);
    const [isExpanded, setIsExpanded] = useState(false);
    const [query, setQuery] = useState("");
    const [loading, setLoading] = useState(false);
    const [context, setContext] = useState({
        previousClass: null,
        previousLocation: null,
        previousMode: null
    });

    const [messages, setMessages] = useState(
        initialMessages || [
            {
                id: 'init-1',
                role: 'agent',
                intent: 'SYSTEM_GREETING',
                text: "Welcome to your scene copilot.\nDescribe a landscape to prepare a retrieval search. Results are candidates for review; sample coordinates are synthetic."
            }
        ]
    );

    const messagesEndRef = useRef(null);

    const scrollToBottom = () => {
        messagesEndRef.current?.scrollIntoView({ behavior: 'smooth' });
    };

    useEffect(() => {
        if (isOpen) {
            scrollToBottom();
        }
    }, [messages, isOpen, loading]);

    const handleClearChat = () => {
        setMessages([
            {
                id: 'init-' + Date.now(),
                role: 'agent',
                intent: 'SYSTEM_GREETING',
                text: "Mission log cleared. Ready for new geospatial directives."
            }
        ]);
        setContext({ previousClass: null, previousLocation: null, previousMode: null });
    };

    const handleExecuteSearch = async (targetQuery) => {
        const textToSend = targetQuery || query;
        if (!textToSend.trim() || loading) return;

        const userMsg = textToSend.trim();
        const userMsgId = 'user-' + Date.now();
        setMessages(prev => [...prev, { id: userMsgId, role: 'user', text: userMsg, timestamp: new Date().toLocaleTimeString() }]);
        setQuery("");
        setLoading(true);

        try {
            const apiBase = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

            // Send query with multi-turn context
            const response = await fetch(`${apiBase}/nlp-search`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    query: userMsg,
                    previousClass: context.previousClass,
                    previousLocation: context.previousLocation,
                    previousMode: context.previousMode
                })
            });

            if (response.ok) {
                const data = await response.json();

                // Update context memory
                if (data.terrainClass) {
                    setContext(prev => ({
                        ...prev,
                        previousClass: data.terrainClass,
                        previousLocation: data.locationName || prev.previousLocation,
                        previousMode: data.searchMode || prev.previousMode
                    }));
                }

                const agentMsgId = 'agent-' + Date.now();
                setMessages(prev => [...prev, {
                    id: agentMsgId,
                    role: 'agent',
                    timestamp: new Date().toLocaleTimeString(),
                    data: data
                }]);

            } else {
                setMessages(prev => [...prev, {
                    id: 'err-' + Date.now(),
                    role: 'agent',
                    intent: 'ERROR',
                    text: "The search service is unavailable. Check the connection and try again."
                }]);
            }
        } catch (err) {
            setMessages(prev => [...prev, {
                id: 'err-' + Date.now(),
                role: 'agent',
                intent: 'ERROR',
                text: `Mission synthesis failed: ${err.message}`
            }]);
        } finally {
            setLoading(false);
        }
    };

    const triggerMissionLaunch = async (data) => {
        const matchedClass = data.terrainClass;
        if (!matchedClass || !SAMPLE_TIFF_MAP[matchedClass]) return;

        const sampleFile = SAMPLE_TIFF_MAP[matchedClass];
        const tifUrl = getTifUrl(sampleFile);

        try {
            const tifResp = await fetch(tifUrl);
            if (!tifResp.ok) throw new Error(`Sample unavailable (HTTP ${tifResp.status})`);
            if (tifResp.ok) {
                const blob = await tifResp.blob();
                const fileName = sampleFile.split('/').pop();
                const fileObj = new File([blob], fileName, { type: 'image/tiff' });

                if (onLaunchSearch) {
                    onLaunchSearch(fileObj, {
                        topK: data.topK || 5,
                        threshold: data.threshold || 0,
                        searchMode: data.searchMode || 'HYBRID',
                        terrainClass: data.terrainClass,
                        bounds: data.bounds || null
                    });
                }
            }
        } catch (e) {
            setMessages(prev => [...prev, { id: `launch-${Date.now()}`, role: 'agent', intent: 'ERROR', text: `Could not start search: ${e.message}` }]);
        }
    };

    if (!isOpen) {
        return (
            <button
                onClick={() => setIsOpen(true)}
                className="copilot-launcher fixed bottom-6 right-6 bg-tactical-accent text-white px-4 py-2.5 rounded border border-tactical-accent hover:opacity-90 z-50 flex items-center gap-2 text-[13px] font-semibold"
                title="Open mission copilot"
                aria-label="Open mission copilot"
            >
                <Command className="w-4 h-4" />
                <span>Mission copilot</span>
            </button>
        );
    }

    return (
        <div className={`copilot-panel fixed bottom-6 right-6 ${isExpanded ? 'w-[640px] h-[720px]' : 'w-[440px] h-[580px]'} bg-tactical-panel border border-tactical-border rounded overflow-hidden z-50 flex flex-col text-[13px]`}>

            {/* Header */}
            <div className="bg-tactical-panel text-tactical-text px-4 py-2.5 flex justify-between items-center border-b border-tactical-border select-none">
                <div className="flex items-center gap-2">
                    <Command className="w-4 h-4 text-tactical-accent" />
                    <div>
                        <div className="font-semibold text-[13px] flex items-center gap-2">
                            <span>Mission copilot</span>
                            <Badge tone="blue">Prithvi-100M</Badge>
                        </div>
                        <div className="text-[11px] text-tactical-muted mt-0.5">
                            <span>Natural-language search over the retrieval index</span>
                        </div>
                    </div>
                </div>

                <div className="flex items-center gap-1">
                    <button
                        onClick={handleClearChat}
                        className="p-1.5 hover:bg-black/5 rounded text-tactical-muted hover:text-tactical-text"
                        title="Clear conversation"
                        aria-label="Clear conversation"
                    >
                        <RotateCcw className="w-3.5 h-3.5" />
                    </button>
                    <button
                        onClick={() => setIsExpanded(!isExpanded)}
                        className="p-1.5 hover:bg-black/5 rounded text-tactical-muted hover:text-tactical-text"
                        title={isExpanded ? "Collapse view" : "Expand view"}
                        aria-label={isExpanded ? "Collapse view" : "Expand view"}
                    >
                        <Maximize2 className="w-3.5 h-3.5" />
                    </button>
                    <button
                        onClick={() => setIsOpen(false)}
                        className="p-1.5 hover:bg-black/5 rounded text-tactical-muted hover:text-tactical-text"
                        title="Close"
                        aria-label="Close"
                    >
                        <X className="w-4 h-4" />
                    </button>
                </div>
            </div>

            {/* Quick Prompt Chips */}
            <div className="px-3 py-2 bg-tactical-panel border-b border-tactical-border flex gap-1.5 overflow-x-auto">
                {QUICK_SUGGESTIONS.map((item, idx) => (
                    <button
                        key={idx}
                        onClick={() => handleExecuteSearch(item.query)}
                        disabled={loading}
                        className="text-xs whitespace-nowrap text-tactical-text border border-tactical-border px-2.5 py-1 rounded hover:border-tactical-accent hover:text-tactical-accent disabled:opacity-40"
                    >
                        {item.label}
                    </button>
                ))}
            </div>

            {/* Chat Body */}
            <div className="flex-1 p-4 overflow-y-auto flex flex-col gap-3">
                {messages.map((m) => (
                    <div key={m.id} className={`flex ${m.role === 'user' ? 'justify-end' : 'justify-start'}`}>
                        {m.role === 'user' ? (
                            <div className="max-w-[85%] bg-tactical-accent/10 border border-tactical-accent/40 rounded px-3 py-2">
                                <div className="text-[11px] text-tactical-muted mb-1 flex items-center justify-between gap-2">
                                    <span>You</span>
                                    <span>{m.timestamp}</span>
                                </div>
                                <div className="text-[13px] font-medium leading-relaxed text-tactical-text">{m.text}</div>
                            </div>
                        ) : (
                            <div className="max-w-[95%] w-full flex flex-col gap-2">
                                {m.intent === 'SYSTEM_GREETING' && (
                                    <div className="bg-tactical-panel border border-tactical-border rounded p-3 text-tactical-text text-xs leading-relaxed">
                                        <div className="whitespace-pre-wrap">{m.text}</div>
                                    </div>
                                )}

                                {m.intent === 'ERROR' && (
                                    <div className="bg-tactical-panel border border-tactical-danger/50 rounded p-3 text-tactical-danger text-xs flex items-center gap-2">
                                        <AlertCircle className="w-4 h-4 shrink-0" />
                                        <span>{m.text}</span>
                                    </div>
                                )}

                                {m.data && (
                                    <div className="bg-tactical-panel border border-tactical-border rounded p-4 flex flex-col gap-3">

                                        {/* Intent & Title Bar */}
                                        <div className="flex items-center justify-between border-b border-tactical-border pb-2">
                                            <div className="flex items-center gap-2">
                                                <span className="font-semibold text-tactical-text text-[13px]">
                                                    {m.data.title || m.data.intent || 'Result'}
                                                </span>
                                            </div>
                                            <div className="flex items-center gap-1.5">
                                            {(m.data.matchScore ?? m.data.confidence) != null && (m.data.matchScore ?? m.data.confidence) > 0 && (
                                                <Badge tone="blue" title="Heuristic keyword-match strength (MiniLM cosine or rule score × 100) — a ranking score, NOT analytic confidence">
                                                    {((m.data.matchScore ?? m.data.confidence) * 100).toFixed(0)}% match
                                                </Badge>
                                            )}
                                            {m.data.parser && (
                                                <Badge title="Which parser produced this result: generative LLM, MiniLM embedding, or deterministic heuristics">
                                                    via {m.data.parser}
                                                </Badge>
                                            )}
                                            </div>
                                        </div>

                                        {/* Entity Badges Row */}
                                        {m.data.intent === 'ORBITAL_SEARCH' && (
                                            <div className="flex flex-wrap gap-1.5">
                                                {m.data.terrainClass && (
                                                    <Badge tone="green">Class: {m.data.terrainClass}</Badge>
                                                )}
                                                {m.data.locationName && (
                                                    <Badge tone="blue">Region: {m.data.locationName}</Badge>
                                                )}
                                                <Badge>Mode: {(m.data.searchMode || 'HYBRID').replace(/_/g, ' ')}</Badge>
                                                <Badge>Top-K: {m.data.topK || 5}</Badge>
                                                {m.data.threshold > 0 && (
                                                    <Badge tone="amber">
                                                        Cutoff ≥{(m.data.threshold * 100).toFixed(0)}%
                                                    </Badge>
                                                )}
                                            </div>
                                        )}

                                        {/* Coverage Alert Notice */}
                                        {m.data.coverageNotice && (
                                            <div className="p-2.5 bg-tactical-panel border border-tactical-warning/50 rounded text-xs leading-relaxed flex items-start gap-2">
                                                <AlertCircle className="w-3.5 h-3.5 text-tactical-warning shrink-0 mt-0.5" />
                                                <span className="text-tactical-text">{m.data.coverageNotice}</span>
                                            </div>
                                        )}

                                        {/* Spectral Insight Box */}
                                        {m.data.spectralInsight && (
                                            <div className="p-3 bg-tactical-dark border border-tactical-border rounded text-xs leading-relaxed whitespace-pre-wrap text-tactical-text">
                                                {m.data.spectralInsight}
                                            </div>
                                        )}

                                        {/* System Telemetry Box */}
                                        {m.data.intent === 'SYSTEM_TELEMETRY' && (
                                            <dl className="grid grid-cols-2 gap-2 text-xs">
                                                <div className="p-2 border border-tactical-border rounded">
                                                    <dt className="text-tactical-muted">Neural backbone</dt>
                                                    <dd className="text-tactical-text font-medium break-all">{m.data.modelId}</dd>
                                                </div>
                                                <div className="p-2 border border-tactical-border rounded">
                                                    <dt className="text-tactical-muted">Parameters / vector</dt>
                                                    <dd className="text-tactical-text font-medium">{m.data.parameterCount} (768-D)</dd>
                                                </div>
                                                <div className="p-2 border border-tactical-border rounded">
                                                    <dt className="text-tactical-muted">Hardware target</dt>
                                                    <dd className="text-tactical-text font-medium">{m.data.hardwareDevice}</dd>
                                                </div>
                                                <div className="p-2 border border-tactical-border rounded">
                                                    <dt className="text-tactical-muted">Catalog</dt>
                                                    <dd className="text-tactical-text font-medium">{m.data.databaseIndexedVectors} HNSW vectors</dd>
                                                </div>
                                            </dl>
                                        )}

                                        {/* Direct Database Matches Previews */}
                                        {m.data.databaseMatches && m.data.databaseMatches.length > 0 && (
                                            <div className="flex flex-col gap-1.5 mt-1">
                                                <span className="text-xs text-tactical-muted font-medium">
                                                    Catalog matches ({m.data.databaseMatches.length})
                                                </span>
                                                <div className="grid grid-cols-2 gap-2">
                                                    {m.data.databaseMatches.map((match, mIdx) => (
                                                        <div key={mIdx} className="p-2 border border-tactical-border rounded flex items-center gap-2">
                                                            <ApiImage
                                                                src={getImageUrl(match.filename)}
                                                                alt={match.filename}
                                                                className="w-10 h-10 object-cover rounded border border-tactical-border shrink-0"
                                                                onError={(e) => { e.target.style.display = 'none'; }}
                                                            />
                                                            <div className="min-w-0 flex-1 text-[11px]">
                                                                <div className="text-tactical-text font-medium truncate">{match.filename}</div>
                                                                <div className="text-tactical-muted font-mono">{match.latitude.toFixed(2)}°, {match.longitude.toFixed(2)}°</div>
                                                                <div className="flex gap-2 mt-0.5 text-tactical-muted">
                                                                    <span>NDVI: {match.ndvi.toFixed(2)}</span>
                                                                    <span>NDWI: {match.ndwi.toFixed(2)}</span>
                                                                </div>
                                                            </div>
                                                        </div>
                                                    ))}
                                                </div>
                                            </div>
                                        )}

                                        {/* Execution Plan / Chain-of-Thought */}
                                        {m.data.executionPlan && (
                                            <div className="flex flex-col gap-1.5 border border-tactical-border rounded p-2.5">
                                                <span className="text-[11px] text-tactical-muted font-medium">
                                                    Execution plan
                                                </span>
                                                <ol className="flex flex-col gap-1 list-decimal list-inside">
                                                    {m.data.executionPlan.map((step, sIdx) => (
                                                        <li key={sIdx} className="text-xs text-tactical-text leading-snug">{step}</li>
                                                    ))}
                                                </ol>
                                            </div>
                                        )}

                                        {/* Interactive Mission Dispatch Button */}
                                        {m.data.intent === 'ORBITAL_SEARCH' && m.data.terrainClass && SAMPLE_TIFF_MAP[m.data.terrainClass] && (
                                            <div className="flex flex-col gap-1 mt-1">
                                                <button
                                                    onClick={() => triggerMissionLaunch(m.data)}
                                                    title={`Launches a similarity query using sample EuroSAT reference GeoTIFF ${SAMPLE_TIFF_MAP[m.data.terrainClass]} against the indexed catalog (not live orbital acquisition)`}
                                                    className="w-full bg-tactical-accent text-white py-2 rounded font-semibold text-[13px] hover:opacity-90 flex items-center justify-center gap-2"
                                                >
                                                    <Play className="w-3.5 h-3.5" />
                                                    <span>Run sample EuroSAT query ({SAMPLE_TIFF_MAP[m.data.terrainClass].split('/').pop()})</span>
                                                </button>
                                                <p className="text-[11px] text-tactical-muted leading-snug">
                                                    Queries the indexed catalog with sample EuroSAT reference GeoTIFF {SAMPLE_TIFF_MAP[m.data.terrainClass]} — not live orbital acquisition.
                                                </p>
                                            </div>
                                        )}
                                    </div>
                                )}
                            </div>
                        )}
                    </div>
                ))}

                {loading && (
                    <div className="flex justify-start">
                        <div className="border border-tactical-border text-tactical-muted p-3 rounded text-xs flex items-center gap-2">
                            <Sparkles className="w-4 h-4" />
                            <span>Reasoning…</span>
                        </div>
                    </div>
                )}
                <div ref={messagesEndRef} />
            </div>

            {/* Input Bar */}
            <div className="p-3 bg-tactical-panel border-t border-tactical-border flex gap-2">
                <input
                    type="text"
                    value={query}
                    onChange={e => setQuery(e.target.value)}
                    onKeyDown={e => e.key === 'Enter' && handleExecuteSearch()}
                    placeholder="Ask, e.g. high NDVI forests in Germany…"
                    aria-label="Chat query"
                    disabled={loading}
                    className="flex-grow bg-tactical-panel border border-tactical-border rounded px-3 py-2 text-tactical-text text-[13px] disabled:opacity-50"
                />
                <button
                    onClick={() => handleExecuteSearch()}
                    disabled={loading || !query.trim()}
                    aria-label="Send"
                    className="bg-tactical-accent text-white px-4 py-2 rounded font-semibold hover:opacity-90 disabled:opacity-40 flex items-center justify-center"
                >
                    <Send className="w-3.5 h-3.5" />
                </button>
            </div>
        </div>
    );
}
