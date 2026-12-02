import { useMediaUrl } from '../utils/useMediaUrl';
import { useState, useEffect, useRef } from 'react';

export const COMPOSITES = [
    { id: 'RGB', name: 'Natural Color', bands: 'RGB preview', desc: 'Original 8-bit RGB preview image' },
    { id: 'CIR', name: 'CIR-Style Palette', bands: 'RGB -> CIR tint', desc: 'Client-side RGB canvas tint mimicking CIR; no NIR band' },
    { id: 'SWIR', name: 'Warm Luma Palette', bands: 'RGB luma tint', desc: 'Client-side RGB amber luminance tint; no SWIR bands' },
    { id: 'NDVI', name: 'Green-Red Ratio', bands: 'RGB (G-R)/(G+R)', desc: 'Client-side visible (G-R)/(G+R) RGB canvas preview; not NIR NDVI' }
];

export function applyFalseColorComposite(data, mode) {
    if (!data || mode === 'RGB') {
        return data;
    }

    for (let i = 0; i < data.length; i += 4) {
        const r = data[i];     // Red
        const g = data[i + 1]; // Green
        const b = data[i + 2]; // Blue

        if (mode === 'CIR') {
            const isGreenVeg = g > r * 0.9 && g > b;
            const isWater = r < 40 && g < 40 && b < 60;

            if (isWater) {
                data[i] = 10;
                data[i + 1] = 15;
                data[i + 2] = 25;
            } else if (isGreenVeg) {
                data[i] = Math.min(255, g * 1.6 + 50);
                data[i + 1] = Math.max(0, r * 0.4);
                data[i + 2] = Math.max(0, b * 0.4);
            } else {
                data[i] = Math.max(0, r * 0.6);
                data[i + 1] = Math.min(255, g * 1.1 + 30);
                data[i + 2] = Math.min(255, b * 1.3 + 40);
            }
        } else if (mode === 'SWIR') {
            const luminance = 0.299 * r + 0.587 * g + 0.114 * b;
            data[i] = Math.min(255, luminance * 1.3 + 20);
            data[i + 1] = Math.min(255, luminance * 0.9);
            data[i + 2] = Math.max(0, luminance * 0.4);
        } else if (mode === 'NDVI') {
            const vegScore = (g - r) / (g + r + 0.001);
            if (vegScore > 0.15) {
                data[i] = 20;
                data[i + 1] = Math.min(255, 120 + vegScore * 200);
                data[i + 2] = 50;
            } else if (vegScore > 0.0) {
                data[i] = 180;
                data[i + 1] = 200;
                data[i + 2] = 40;
            } else {
                data[i] = 160;
                data[i + 1] = 90;
                data[i + 2] = 40;
            }
        }
    }

    return data;
}

export default function FalseColorViewer({ imageSrc, className = "", initialMode = 'RGB', alt = 'Scene preview' }) {
    const resolvedImageSrc = useMediaUrl(imageSrc);
    const [mode, setMode] = useState(initialMode);
    const [loadError, setLoadError] = useState(null);
    const [corsFallback, setCorsFallback] = useState(false);
    const canvasRef = useRef(null);

    useEffect(() => {
        if (!resolvedImageSrc) return;
        let cancelled = false;
        const img = new Image();
        img.crossOrigin = "anonymous";
        img.src = resolvedImageSrc;

        img.onerror = () => {
            if (!cancelled) setLoadError('Preview image could not be loaded');
        };

        img.onload = () => {
            if (cancelled) return;
            setLoadError(null);
            setCorsFallback(false);
            const canvas = canvasRef.current;
            if (!canvas) return;
            const ctx = canvas.getContext('2d');
            canvas.width = img.naturalWidth || 224;
            canvas.height = img.naturalHeight || 224;

            ctx.drawImage(img, 0, 0, canvas.width, canvas.height);

            if (mode === 'RGB') {
                return;
            }

            // Non-RGB modes are client-side RGB canvas visualizations/approximations,
            // NOT measured Sentinel-2 band math.
            let imgData;
            try {
                imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
            } catch {
                // Backend without CORS headers taints the canvas: keep the RGB
                // frame and say so instead of killing the panel.
                if (!cancelled) setCorsFallback(true);
                return;
            }
            applyFalseColorComposite(imgData.data, mode);
            ctx.putImageData(imgData, 0, 0);
        };
        return () => { cancelled = true; };
    }, [resolvedImageSrc, mode]);

    const activeComposite = COMPOSITES.find(c => c.id === mode);

    return (
        <div className={`relative flex flex-col bg-tactical-panel rounded border border-tactical-border overflow-hidden ${className}`}>
            {loadError && (
                <div className="text-[10px] text-red-300 bg-red-500/10 border-b border-red-500/30 px-2 py-1">
                    {loadError}
                </div>
            )}
            {corsFallback && (
                <div className="text-[10px] text-yellow-300 bg-yellow-500/10 border-b border-yellow-500/30 px-2 py-1">
                    CIR/SWIR/NDVI need image CORS headers — showing RGB. Modes are client-side RGB canvas visualizations, not measured Sentinel-2 band math.
                </div>
            )}
            {/* False Color Canvas Display */}
            <div className="relative w-full aspect-square bg-black overflow-hidden flex items-center justify-center">
                <canvas
                    ref={canvasRef}
                    role="img"
                    aria-label={alt}
                    className="w-full h-full object-cover"
                />

                {/* Mode badge overlay */}
                <div className="absolute top-2 left-2 bg-tactical-panel border border-tactical-border px-2 py-0.5 rounded text-[11px] flex items-center gap-1.5">
                    <span className="w-1.5 h-1.5 rounded-full bg-tactical-accent" aria-hidden="true" />
                    <span className="text-tactical-text font-semibold">{mode}</span>
                    {mode !== 'RGB' && (
                        <span title="Client-side RGB canvas approximation — not measured Sentinel-2 band math" className="text-tactical-warning text-[11px] font-medium">
                            RGB approx
                        </span>
                    )}
                    <span className="text-tactical-muted" aria-hidden="true">|</span>
                    <span className="text-tactical-muted text-[11px]">{activeComposite?.bands}</span>
                </div>
            </div>

            {/* Composite Selector Buttons */}
            <div className="grid grid-cols-4 gap-1 p-1.5 border-t border-tactical-border">
                {COMPOSITES.map(comp => (
                    <button
                        key={comp.id}
                        onClick={() => { setLoadError(null); setCorsFallback(false); setMode(comp.id); }}
                        aria-pressed={mode === comp.id}
                        className={`py-1 px-1 text-[11px] rounded flex flex-col items-center ${
                            mode === comp.id
                                ? 'bg-tactical-accent text-white font-semibold'
                                : 'text-tactical-muted hover:text-tactical-text hover:bg-black/5'
                        }`}
                        title={comp.desc}
                    >
                        <span>{comp.id}</span>
                    </button>
                ))}
            </div>

            <p className="px-2 py-1.5 border-t border-tactical-border text-[11px] leading-snug text-tactical-muted">
                Client-side RGB canvas visualizations/approximations, not measured Sentinel-2 band math.
            </p>
        </div>
    );
}
