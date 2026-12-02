import { describe, it, expect } from 'vitest';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import FalseColorViewer, { COMPOSITES, applyFalseColorComposite } from './FalseColorViewer.jsx';

describe('FalseColorViewer', () => {
  it('defines honest RGB-canvas descriptions in COMPOSITES without Sentinel-2 band math claims', () => {
    expect(COMPOSITES.map((c) => c.id)).toEqual(['RGB', 'CIR', 'SWIR', 'NDVI']);
    for (const comp of COMPOSITES) {
      expect(comp.bands).not.toContain('B08 - B04 - B03');
      expect(comp.bands).not.toContain('B12 - B8A - B04');
      expect(comp.bands).not.toContain('(NIR-Red)/(NIR+Red)');
      expect(comp.bands).toMatch(/^RGB/);
    }
  });

  it('applyFalseColorComposite leaves RGB pixels unchanged', () => {
    const px = new Uint8ClampedArray([30, 120, 40, 255]);
    applyFalseColorComposite(px, 'RGB');
    expect(Array.from(px)).toEqual([30, 120, 40, 255]);
  });

  it('applyFalseColorComposite transforms vegetation, water, and urban pixels in CIR mode', () => {
    const veg = new Uint8ClampedArray([30, 120, 40, 255]);
    applyFalseColorComposite(veg, 'CIR');
    expect(Array.from(veg)).toEqual([242, 12, 16, 255]);

    const water = new Uint8ClampedArray([10, 20, 30, 255]);
    applyFalseColorComposite(water, 'CIR');
    expect(Array.from(water)).toEqual([10, 15, 25, 255]);

    const urban = new Uint8ClampedArray([120, 100, 90, 255]);
    applyFalseColorComposite(urban, 'CIR');
    expect(urban[2]).toBeGreaterThan(urban[0]);
  });

  it('applyFalseColorComposite applies amber luminance tint in SWIR mode', () => {
    const px = new Uint8ClampedArray([100, 150, 50, 255]);
    applyFalseColorComposite(px, 'SWIR');
    expect(px[0]).toBeGreaterThan(px[1]);
    expect(px[1]).toBeGreaterThan(px[2]);
    expect(px[3]).toBe(255);
  });

  it('applyFalseColorComposite buckets green-red ratio in NDVI mode', () => {
    const canopy = new Uint8ClampedArray([30, 120, 40, 255]);
    applyFalseColorComposite(canopy, 'NDVI');
    expect(canopy[0]).toBe(20);
    expect(canopy[1]).toBeGreaterThan(200);
    expect(canopy[2]).toBe(50);

    const barren = new Uint8ClampedArray([120, 100, 90, 255]);
    applyFalseColorComposite(barren, 'NDVI');
    expect(Array.from(barren)).toEqual([160, 90, 40, 255]);
  });

  it('renders persistent RGB canvas disclosure and forwards alt across modes', () => {
    for (const mode of ['RGB', 'CIR', 'SWIR', 'NDVI']) {
      const html = renderToStaticMarkup(
        React.createElement(FalseColorViewer, {
          imageSrc: '/api/v1/intelligence/image/Forest/Forest_1.png',
          initialMode: mode,
          alt: 'Forest_1.png',
        })
      );

      expect(html).toContain('role="img"');
      expect(html).toContain('aria-label="Forest_1.png"');
      expect(html).toContain('Client-side RGB canvas visualizations/approximations, not measured Sentinel-2 band math.');
      expect(html).not.toContain('B08 - B04 - B03');
      expect(html).not.toContain('B12 - B8A - B04');
      expect(html).not.toContain('(NIR-Red)/(NIR+Red)');

      if (mode !== 'RGB') {
        expect(html).toContain('RGB approx');
      }
    }
  });
});
