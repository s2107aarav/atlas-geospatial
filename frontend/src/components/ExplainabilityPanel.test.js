import { describe, it, expect } from 'vitest';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import ExplainabilityPanel from './ExplainabilityPanel.jsx';

const mockResult = {
  filename: 'Forest/Forest_1.tif',
  terrainClass: 'Forest',
  similarityScore: 0.94,
  vitScore: 0.94,
  ndviScore: 0.72,
  ndwiScore: -0.18,
  brightnessScore: 0.25,
  latitude: 48.137,
  longitude: 11.576,
};

describe('ExplainabilityPanel', () => {
  it('uses B02, B03, B04, B8A, B11, B12 defaults and honest RGB preview labels when queryStats is omitted', () => {
    const html = renderToStaticMarkup(
      React.createElement(ExplainabilityPanel, {
        result: mockResult,
        queryStats: undefined,
        taskId: 'task-1',
        queryImgSrc: '/api/v1/intelligence/image/Forest/Forest_1.png',
      })
    );

    expect(html).toContain('B02, B03, B04, B8A, B11, B12');
    expect(html).toContain('RGB &amp; false-color preview');
    expect(html).toContain('4 RGB canvas modes');
    expect(html).toContain('Spectral signature (B02, B03, B04, B8A, B11, B12)');
    expect(html).toContain('Spectral angle unavailable.');
    expect(html).toContain('Both captures need measured six-band spectra.');
    expect(html).toContain('B8A');
    expect(html).toContain('B11');
    expect(html).toContain('B12');

    expect(html).not.toContain('B05');
    expect(html).not.toContain('B06');
    expect(html).not.toContain('B07');
    expect(html).not.toContain('B02-B07');
    expect(html).not.toContain('B2–B7');
    expect(html).not.toContain('B02–B07');
    expect(html).not.toContain('Multispectral view');
  });

  it('respects explicit queryStats overrides', () => {
    const html = renderToStaticMarkup(
      React.createElement(ExplainabilityPanel, {
        result: mockResult,
        queryStats: {
          modelId: 'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',
          modelClass: 'OfficialPrithviFeatures',
          bandConfiguration: 'B02,B03,B04,B8A,B11,B12',
          embeddingDimension: 768,
          modelRevision: 'abc1234',
          isPretrained: true,
        },
        taskId: 'task-2',
        queryImgSrc: '/api/v1/intelligence/image/Forest/Forest_1.png',
      })
    );

    expect(html).toContain('B02,B03,B04,B8A,B11,B12');
    expect(html).toContain('rev abc1234');
    expect(html).toContain('pretrained');
  });
});
