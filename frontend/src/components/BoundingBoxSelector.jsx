import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import Map, { NavigationControl, useMap } from '@vis.gl/react-maplibre';
import 'maplibre-gl/dist/maplibre-gl.css';
import { SATELLITE_STYLE } from '../utils/mapStyle';

const DEFAULT_VIEW = { longitude: 2.3522, latitude: 48.8566, zoom: 4 };

function orderedBounds(first, second) {
  const minLat = Math.max(-90, Math.min(first.lat, second.lat));
  const maxLat = Math.min(90, Math.max(first.lat, second.lat));
  const minLon = Math.max(-180, Math.min(first.lng, second.lng));
  const maxLon = Math.min(180, Math.max(first.lng, second.lng));
  if (minLat >= maxLat || minLon >= maxLon) return null;
  return [minLat, maxLat, minLon, maxLon];
}

function BoundsOutline({ bounds }) {
  const { current: mapRef } = useMap();
  const outline = useRef(null);

  useLayoutEffect(() => {
    const map = mapRef.getMap();
    const element = outline.current;
    const [minLat, maxLat, minLon, maxLon] = bounds;
    const update = () => {
      const topLeft = map.project([minLon, maxLat]);
      const bottomRight = map.project([maxLon, minLat]);
      element.style.transform = `translate(${topLeft.x}px, ${topLeft.y}px)`;
      element.style.width = `${bottomRight.x - topLeft.x}px`;
      element.style.height = `${bottomRight.y - topLeft.y}px`;
    };
    update();
    map.on('move', update);
    map.on('resize', update);
    return () => {
      map.off('move', update);
      map.off('resize', update);
    };
  }, [bounds, mapRef]);

  return <div aria-hidden="true" className="absolute inset-0 pointer-events-none overflow-hidden">
    <div ref={outline} className="bbox-outline absolute top-0 left-0 border-2 border-sky-300 bg-sky-400/25 ring-1 ring-[#123b57]" />
  </div>;
}

function BoundingBoxMap({ bounds, setBounds }) {
  const [expanded, setExpanded] = useState(false);
  const [drawing, setDrawing] = useState(true);
  const [view, setView] = useState(DEFAULT_VIEW);
  const [draftBounds, setDraftBounds] = useState(null);
  const [firstCorner, setFirstCorner] = useState(null);
  const mapRef = useRef(null);
  const press = useRef(null);
  const attachMap = useCallback(ref => {
    mapRef.current = ref;
    if (!ref) return;
    const map = ref.getMap();
    map.keyboard.disableRotation();
    map.touchZoomRotate.disableRotation();
  }, []);

  const cancelDrawing = () => {
    press.current = null;
    setFirstCorner(null);
    setDraftBounds(null);
  };

  const getCorner = event => {
    const map = mapRef.current;
    if (!map) return null;
    const rect = event.currentTarget.getBoundingClientRect();
    const x = Math.max(0, Math.min(rect.width, event.clientX - rect.left));
    const y = Math.max(0, Math.min(rect.height, event.clientY - rect.top));
    return map.unproject([x, y]);
  };

  const startPointer = event => {
    if (!event.isPrimary || event.button !== 0) return;
    mapRef.current?.stop();
    const corner = getCorner(event);
    if (!corner) return;
    press.current = { id: event.pointerId, corner, x: event.clientX, y: event.clientY };
    event.currentTarget.setPointerCapture(event.pointerId);
  };

  const movePointer = event => {
    if (!event.isPrimary) return;
    const start = firstCorner || press.current?.corner;
    if (start) setDraftBounds(orderedBounds(start, getCorner(event) ?? start));
  };

  const finishPointer = event => {
    const start = press.current;
    if (start?.id !== event.pointerId) return;
    press.current = null;
    const end = getCorner(event);
    if (!end) return;
    const wasDrag = Math.hypot(event.clientX - start.x, event.clientY - start.y) >= 4;
    if (!firstCorner && !wasDrag) {
      setFirstCorner(end);
      return;
    }
    const nextBounds = orderedBounds(firstCorner || start.corner, end);
    cancelDrawing();
    if (nextBounds) setBounds(nextBounds);
  };

  const toggleSize = () => {
    const map = mapRef.current;
    if (map) {
      const { lng, lat } = map.getCenter();
      setView({ longitude: lng, latitude: lat, zoom: map.getZoom() });
    }
    cancelDrawing();
    setExpanded(value => !value);
  };

  const visibleBounds = draftBounds || bounds;
  const content = (
    <div
      className={expanded ? 'fixed inset-2 md:inset-10 z-[9999] bg-tactical-panel border border-tactical-border flex flex-col shadow-xl' : 'w-full border border-tactical-border relative mt-2 flex flex-col rounded overflow-hidden'}
      onKeyDown={event => {
        if (event.key !== 'Escape') return;
        if (firstCorner || press.current) cancelDrawing();
        else if (expanded) toggleSize();
      }}
    >
      <div className="bg-tactical-panel border-b border-tactical-border p-2 flex flex-wrap gap-2 justify-between items-center shrink-0">
        <div className="flex gap-2" role="group" aria-label="Map interaction mode">
          {[['Pan', false], ['Draw area', true]].map(([label, draw]) => (
            <button key={label} type="button" aria-pressed={drawing === draw}
              onClick={() => { cancelDrawing(); setDrawing(draw); }}
              className={`text-xs px-2 py-1 border rounded ${drawing === draw ? 'border-tactical-accent text-tactical-accent' : 'border-tactical-border text-tactical-muted'}`}>
              {label}
            </button>
          ))}
        </div>
        <button type="button" onClick={toggleSize} className="text-xs px-2 py-1 border border-tactical-border rounded text-tactical-muted hover:text-tactical-text">{expanded ? 'Collapse' : 'Enlarge'}</button>
      </div>
      <div className={expanded ? 'flex-1 min-h-0 relative' : 'h-52 relative'}>
        <Map ref={attachMap} initialViewState={view} mapStyle={SATELLITE_STYLE} renderWorldCopies={false}
          dragRotate={false} pitchWithRotate={false} touchPitch={false} maxPitch={0}>
          <NavigationControl position="top-right" showCompass={false} />
          {visibleBounds && <BoundsOutline bounds={visibleBounds} />}
        </Map>
        {drawing && <div className="bbox-draw-surface absolute inset-0 z-[1] cursor-crosshair touch-none select-none"
          onPointerDown={startPointer} onPointerMove={movePointer} onPointerUp={finishPointer}
          onPointerCancel={cancelDrawing} onLostPointerCapture={() => { if (press.current) cancelDrawing(); }} />}
      </div>
      <div className="p-2 text-[11px] text-tactical-muted border-t border-tactical-border">
        <p>{drawing ? firstCorner ? 'Select the opposite corner.' : 'Drag a box or select two opposite corners.' : 'Move or zoom the map, then choose Draw area.'}</p>
        {bounds && <div className="flex items-start justify-between gap-2 mt-1">
          <p role="status"><strong className="text-tactical-text">Area set</strong><br />
            Lat {bounds[0].toFixed(4)} to {bounds[1].toFixed(4)}<br />Lon {bounds[2].toFixed(4)} to {bounds[3].toFixed(4)}
          </p>
          <button type="button" onClick={() => { cancelDrawing(); setBounds(null); }} className="text-tactical-accent underline">Clear area</button>
        </div>}
      </div>
    </div>
  );

  return expanded ? createPortal(content, document.body) : content;
}

export default function BoundingBoxSelector({ bounds, setBounds, enabled, setEnabled }) {
  return <div className="mt-6 border-t border-tactical-border pt-4">
    <div className="flex justify-between items-center gap-2 mb-2">
      <span className="text-tactical-text text-xs font-semibold">Spatial bounding box</span>
      <button type="button" aria-label="Spatial bounding box" aria-pressed={enabled}
        onClick={() => { if (enabled) setBounds(null); setEnabled(!enabled); }}
        className={`text-xs px-2 py-1 border rounded ${enabled ? 'border-tactical-accent text-tactical-accent' : 'border-tactical-border text-tactical-muted'}`}>
        {enabled ? 'On' : 'Off'}
      </button>
    </div>
    {enabled && <>
      <p className="text-[11px] text-tactical-muted">Filters matches when you analyze an uploaded image or a EuroSAT scene.</p>
      <BoundingBoxMap bounds={bounds} setBounds={setBounds} />
    </>}
  </div>;
}
