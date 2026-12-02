import ApiImage from './ApiImage';
import { useState, useRef, useEffect } from 'react';
import { X, Split, Sparkles } from '../icons';
import { getImageUrl, getQueryImageUrl } from '../utils/media';

export default function SwipeCompareModal({ isOpen, onClose, queryImgSrc, taskId, targetResult }) {
    const [sliderPos, setSliderPos] = useState(50); // percentage 0 - 100
    const [diffMode, setDiffMode] = useState(false);
    const containerRef = useRef(null);
    const isDragging = useRef(false);

    useEffect(() => {
        if (!isOpen) return;
        const onKey = (e) => { if (e.key === 'Escape') onClose(); };
        window.addEventListener('keydown', onKey);
        return () => window.removeEventListener('keydown', onKey);
    }, [isOpen, onClose]);

    if (!isOpen || !targetResult) return null;

    const targetImgSrc = getImageUrl(targetResult.filename);
    const querySrc = taskId ? getQueryImageUrl(taskId) : queryImgSrc;

    const handleMouseDown = () => {
        isDragging.current = true;
    };

    const handleMouseUp = () => {
        isDragging.current = false;
    };

    const handleMouseMove = (e) => {
        if (!isDragging.current || !containerRef.current) return;
        const rect = containerRef.current.getBoundingClientRect();
        const x = e.clientX - rect.left;
        const percentage = Math.max(0, Math.min(100, (x / rect.width) * 100));
        setSliderPos(percentage);
    };

    const handleTouchMove = (e) => {
        if (!containerRef.current || !e.touches[0]) return;
        const rect = containerRef.current.getBoundingClientRect();
        const x = e.touches[0].clientX - rect.left;
        const percentage = Math.max(0, Math.min(100, (x / rect.width) * 100));
        setSliderPos(percentage);
    };

    return (
        <div className="fixed inset-0 z-50 bg-black/60 flex items-center justify-center p-4" onClick={onClose}>
            <div
                role="dialog"
                aria-modal="true"
                aria-label={`Swipe compare: ${targetResult.filename}`}
                onClick={(e) => e.stopPropagation()}
                className="bg-tactical-panel border border-tactical-border rounded w-full max-w-[760px] max-h-[calc(100dvh-1rem)] overflow-hidden flex flex-col"
            >
                {/* Header */}
                <div className="flex justify-between items-center px-4 py-2.5 border-b border-tactical-border">
                    <div className="flex items-center gap-2 shrink-0">
                        <Split className="w-4 h-4 text-tactical-accent" />
                        <span className="text-[13px] font-semibold text-tactical-text">
                            Swipe compare
                        </span>
                        <span className="text-[11px] text-tactical-muted">
                            {targetResult.terrainClass} · {(targetResult.similarityScore * 100).toFixed(1)}%
                        </span>
                    </div>
                    <div className="flex items-center gap-2">
                        <button
                            onClick={() => setDiffMode(!diffMode)}
                            aria-pressed={diffMode}
                            className={`text-xs px-2.5 py-1 rounded border flex items-center gap-1 ${
                                diffMode ? 'bg-tactical-danger text-white border-tactical-danger' : 'text-tactical-muted border-tactical-border hover:text-tactical-text'
                            }`}
                        >
                            <Sparkles className="w-3 h-3" />
                            <span>Difference {diffMode ? 'on' : 'off'}</span>
                        </button>
                        <button
                            onClick={onClose}
                            aria-label="Close dialog"
                            className="p-1 rounded text-tactical-muted hover:text-tactical-text hover:bg-black/5"
                        >
                            <X className="w-4 h-4" />
                        </button>
                    </div>
                </div>

                {/* Main Swipe Inspector Area */}
                <div className="min-h-0 flex-1 p-3 sm:p-4 flex flex-col items-center justify-center bg-black overflow-hidden">
                    <div
                        ref={containerRef}
                        onMouseDown={handleMouseDown}
                        onMouseUp={handleMouseUp}
                        onMouseMove={handleMouseMove}
                        onTouchMove={handleTouchMove}
                        onMouseLeave={handleMouseUp}
                        className="relative w-[min(420px,calc(100vw-2rem))] aspect-square max-h-[calc(100dvh-8rem)] rounded overflow-hidden border border-tactical-border select-none cursor-ew-resize touch-none"
                    >
                        {/* Underneath Layer: Query Image */}
                        <ApiImage
                            src={querySrc}
                            alt="Query"
                            className={`absolute inset-0 w-full h-full object-cover pointer-events-none ${diffMode ? 'filter invert contrast-150' : ''}`}
                        />
                        <div className="absolute top-3 left-3 bg-black px-2 py-1 rounded text-[11px] text-tactical-text font-semibold pointer-events-none">
                            {querySrc ? 'Query' : 'Query preview unavailable'}
                        </div>

                        {/* Top Layer: Target Matched Image with clipPath */}
                        <div
                            className="absolute inset-0 overflow-hidden pointer-events-none"
                            style={{ clipPath: `polygon(${sliderPos}% 0, 100% 0, 100% 100%, ${sliderPos}% 100%)` }}
                        >
                            <ApiImage
                                src={targetImgSrc}
                                alt="Matched Target"
                                className="absolute inset-0 w-full h-full object-cover"
                            />
                            <div className="absolute top-3 right-3 bg-black px-2 py-1 rounded text-[11px] text-tactical-text font-semibold pointer-events-none">
                                Match
                            </div>
                        </div>

                        {/* Divider Line & Handle */}
                        <div
                            className="absolute top-0 bottom-0 w-1 bg-tactical-accent pointer-events-none flex items-center justify-center"
                            style={{ left: `${sliderPos}%` }}
                        >
                            <div className="w-7 h-7 -ml-3.5 bg-black border-2 border-tactical-accent rounded-full flex items-center justify-center text-tactical-accent">
                                <Split className="w-3.5 h-3.5" />
                            </div>
                        </div>
                    </div>

                    <div className="mt-3 text-[11px] text-tactical-muted flex flex-wrap justify-center items-center gap-x-4 gap-y-1 text-center">
                        <span>Drag across the image to compare</span>
                        <span className="text-tactical-text font-semibold">Slider {sliderPos.toFixed(0)}%</span>
                    </div>
                </div>

                {/* Footer details */}
                <div className="p-3 border-t border-tactical-border flex flex-wrap gap-x-4 gap-y-1 justify-between items-center text-[11px] text-tactical-muted shrink-0">
                    <div>Coordinates <strong className="text-tactical-text font-mono">{targetResult.latitude.toFixed(5)}°, {targetResult.longitude.toFixed(5)}°</strong></div>
                    <div>File <strong className="text-tactical-text font-mono">{targetResult.filename}</strong></div>
                    <div>Similarity <strong className="text-tactical-text">{(targetResult.similarityScore * 100).toFixed(2)}%</strong></div>
                </div>
            </div>
        </div>
    );
}
