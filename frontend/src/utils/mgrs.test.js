import { describe, it, expect } from 'vitest';
import { latLonToMGRS, formatGeodetic } from './mgrs.js';

// first frontend tests. Pure-logic only (no DOM): the MGRS converter
// feeds every HUD, dossier, and card in the product, and its precision label
// was wrong once already (100m claimed, 10m computed).
describe('latLonToMGRS', () => {
  it('returns 10m precision (4+4 digits), not 100m', () => {
    const mgrs = latLonToMGRS(48.8566, 2.3522);
    const parts = mgrs.split(' ');
    expect(parts).toHaveLength(4);
    expect(parts[2]).toMatch(/^\d{4}$/);
    expect(parts[3]).toMatch(/^\d{4}$/);
  });

  it('guards non-finite input instead of printing NaN', () => {
    expect(latLonToMGRS(NaN, NaN)).toBe('INVALID COORDINATES');
    expect(latLonToMGRS(48.8, Infinity)).toBe('INVALID COORDINATES');
  });

  it('bounds-checks poles and antimeridian', () => {
    expect(latLonToMGRS(-81, 0)).toBe('OUT OF BOUNDS');
    expect(latLonToMGRS(85, 0)).toBe('OUT OF BOUNDS');
    expect(latLonToMGRS(0, 181)).toBe('OUT OF BOUNDS');
  });

  it('is deterministic per coordinate', () => {
    expect(latLonToMGRS(50.94, 6.96)).toBe(latLonToMGRS(50.94, 6.96));
  });
});

describe('formatGeodetic', () => {
  it('hemispheres correctly', () => {
    expect(formatGeodetic(48.85, 2.35)).toContain('N');
    expect(formatGeodetic(-33.8, -70.6)).toContain('S');
  });
});
