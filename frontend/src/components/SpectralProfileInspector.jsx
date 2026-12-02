import { useMemo } from 'react';
import { spectralAngleDegrees } from '../utils/spectral';
import { Activity } from '../icons';

const BANDS = [
    { id: 'B02', name: 'Blue', wl: '490 nm', color: '#38bdf8' },
    { id: 'B03', name: 'Green', wl: '560 nm', color: '#4ade80' },
    { id: 'B04', name: 'Red', wl: '665 nm', color: '#f87171' },
    { id: 'B8A', name: 'Narrow NIR', wl: '865 nm', color: '#fb923c' },
    { id: 'B11', name: 'SWIR-1', wl: '1610 nm', color: '#f43f5e' },
    { id: 'B12', name: 'SWIR-2', wl: '2190 nm', color: '#a855f7' }
];

export default function SpectralProfileInspector({ result, queryStats }) {
    const { targetCurve, queryCurve, samAngleDeg } = useMemo(() => {
        const target = result?.spectralSignature;
        const query = queryStats?.spectralSignature;
        const angle = spectralAngleDegrees(query, target);
        return { targetCurve: target || [], queryCurve: query || [], samAngleDeg: angle };
    }, [result, queryStats]);

    if (!result) return null;
    if (samAngleDeg === null) return (
        <div className="rounded border border-tactical-border p-3 text-xs text-tactical-muted">
            Spectral angle unavailable. Both captures need measured six-band spectra.
        </div>
    );

    // SVG Chart dimensions
    const width = 360;
    const height = 120;
    const padding = 25;
    const maxVal = Math.max(...targetCurve, ...queryCurve, 0.01) * 1.1;

    const getX = (idx) => padding + (idx / (BANDS.length - 1)) * (width - 2 * padding);
    const getY = (val) => height - padding - (val / maxVal) * (height - 2 * padding);

    const queryPoints = queryCurve.map((v, i) => `${getX(i)},${getY(v)}`).join(' ');
    const targetPoints = targetCurve.map((v, i) => `${getX(i)},${getY(v)}`).join(' ');

    return (
        <div className="flex flex-col rounded border border-tactical-border p-3">
            {/* Header with SAM Metric */}
            <div className="flex justify-between items-center mb-2 pb-1 border-b border-tactical-border">
                <div className="flex items-center gap-1.5 text-xs text-tactical-text font-semibold">
                    <Activity className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>Measured spectral response (B02–B12)</span>
                </div>
                <div className="flex items-center gap-2 text-[11px]">
                    <span className="text-tactical-muted">SAM:</span>
                    <span className="font-semibold text-tactical-text">
                        {samAngleDeg.toFixed(2)}°
                    </span>
                </div>
            </div>

            {/* SVG Multi-Band Reflectance Chart */}
            <div className="relative w-full flex justify-center rounded border border-tactical-border p-1">
                <svg viewBox={`0 0 ${width} ${height}`} className="w-full h-28 overflow-visible" role="img" aria-label="Measured spectral response curves">
                    {/* Grid lines */}
                    {[maxVal / 3, 2 * maxVal / 3, maxVal].map((gridVal, i) => (
                        <g key={i}>
                            <line
                                x1={padding}
                                y1={getY(gridVal)}
                                x2={width - padding}
                                y2={getY(gridVal)}
                                stroke="currentColor"
                                strokeOpacity="0.12"
                                strokeDasharray="3,3"
                            />
                            <text
                                x={padding - 4}
                                y={getY(gridVal) + 3}
                                fill="currentColor"
                                opacity="0.55"
                                fontSize="7"
                                textAnchor="end"
                                className="text-tactical-muted"
                            >
                                {gridVal.toFixed(2)}
                            </text>
                        </g>
                    ))}

                    {/* Query Image Line */}
                    <polyline
                        points={queryPoints}
                        fill="none"
                        stroke="currentColor"
                        className="text-tactical-success"
                        strokeWidth="2.5"
                        strokeLinecap="round"
                        strokeLinejoin="round"
                    />

                    {/* Target Image Line */}
                    <polyline
                        points={targetPoints}
                        fill="none"
                        stroke="currentColor"
                        className="text-tactical-accent"
                        strokeWidth="2"
                        strokeDasharray="4,3"
                        strokeLinecap="round"
                        strokeLinejoin="round"
                    />

                    {/* Band Data Points */}
                    {BANDS.map((band, idx) => {
                        const qY = getY(queryCurve[idx] || 0);
                        const tY = getY(targetCurve[idx] || 0);
                        const x = getX(idx);
                        return (
                            <g key={band.id}>
                                <circle cx={x} cy={qY} r="3.5" fill="currentColor" className="text-tactical-success" />
                                <circle cx={x} cy={tY} r="3" fill="currentColor" className="text-tactical-accent" />
                                {/* Band Label below X axis */}
                                <text
                                    x={x}
                                    y={height - 5}
                                    fill="currentColor"
                                    opacity="0.75"
                                    fontSize="7.5"
                                    fontWeight="bold"
                                    textAnchor="middle"
                                >
                                    {band.id}
                                </text>
                            </g>
                        );
                    })}
                </svg>
            </div>

            {/* Legend & Band Table */}
            <div className="flex justify-between items-center mt-2 text-[11px] text-tactical-muted">
                <div className="flex items-center gap-3">
                    <span className="flex items-center gap-1">
                        <span className="w-2.5 h-1 bg-tactical-success inline-block rounded-full" aria-hidden="true" /> Query
                    </span>
                    <span className="flex items-center gap-1">
                        <span className="w-2.5 h-1 bg-tactical-accent inline-block rounded-full" aria-hidden="true" /> Retrieved
                    </span>
                </div>
                <div>
                    490 nm → 2190 nm · measured band means
                </div>
            </div>
        </div>
    );
}
