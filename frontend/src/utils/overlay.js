// Pure overlay math for analysis viewers (no DOM — vitest-covered).
// All coordinates in image pixels unless noted.

export function fitRect(imgW, imgH, boxW, boxH) {
  if (!(imgW > 0 && imgH > 0 && boxW > 0 && boxH > 0)) {
    throw new Error('positive dimensions required');
  }
  const scale = Math.min(boxW / imgW, boxH / imgH);
  const w = imgW * scale;
  const h = imgH * scale;
  return { scale, w, h, ox: (boxW - w) / 2, oy: (boxH - h) / 2 };
}

export function scalePolygon(poly, scale, ox, oy) {
  if (!Array.isArray(poly)) throw new Error('polygon array required');
  if (!(scale > 0)) throw new Error('positive scale required');
  return poly.map(([x, y]) => [x * scale + ox, y * scale + oy]);
}

export function scaleBox(box, scale, ox, oy) {
  for (const k of ['cx', 'cy', 'w', 'h']) {
    if (!Number.isFinite(box[k])) throw new Error(`box.${k} must be finite`);
  }
  return {
    cx: box.cx * scale + ox,
    cy: box.cy * scale + oy,
    w: box.w * scale,
    h: box.h * scale,
    rot: box.rot || 0,
  };
}

export function swipeClip(sliderPct, width) {
  const p = Math.max(0, Math.min(100, sliderPct));
  return Math.round((p / 100) * width);
}

export function changedFraction(mask) {
  // mask: 2D array-like of 0/1 (or Uint8Array rows). Returns {changed, total, fraction}.
  let changed = 0;
  let total = 0;
  for (const row of mask) {
    for (const v of row) {
      total += 1;
      if (v) changed += 1;
    }
  }
  if (total === 0) throw new Error('empty mask');
  return { changed, total, fraction: changed / total };
}

export function filterByScore(objects, minScore) {
  if (!(minScore >= 0 && minScore < 1)) throw new Error('minScore must be in [0, 1)');
  return (objects || []).filter((o) => Number(o.score) >= minScore);
}
