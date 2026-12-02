import { describe, it, expect } from 'vitest';
import { fitRect, scalePolygon, scaleBox, swipeClip, changedFraction, filterByScore } from './overlay';

describe('overlay math', () => {
  it('fitRect letterboxes', () => {
    const f = fitRect(200, 100, 100, 100);
    expect(f.scale).toBeCloseTo(0.5);
    expect(f.w).toBeCloseTo(100);
    expect(f.h).toBeCloseTo(50);
    expect(f.ox).toBeCloseTo(0);
    expect(f.oy).toBeCloseTo(25);
    expect(() => fitRect(0, 10, 10, 10)).toThrow();
  });

  it('scales polygons and boxes', () => {
    expect(scalePolygon([[10, 20]], 2, 5, 5)).toEqual([[25, 45]]);
    const b = scaleBox({ cx: 10, cy: 20, w: 40, h: 20, rot: 5 }, 2, 5, 5);
    expect(b).toEqual({ cx: 25, cy: 45, w: 80, h: 40, rot: 5 });
    expect(() => scaleBox({ cx: NaN, cy: 0, w: 1, h: 1 }, 1, 0, 0)).toThrow();
    expect(() => scalePolygon('x', 1, 0, 0)).toThrow();
  });

  it('swipe clip clamps', () => {
    expect(swipeClip(50, 200)).toBe(100);
    expect(swipeClip(-5, 200)).toBe(0);
    expect(swipeClip(150, 200)).toBe(200);
  });

  it('changed fraction counts', () => {
    expect(changedFraction([[0, 1], [1, 1]])).toEqual({ changed: 3, total: 4, fraction: 0.75 });
    expect(() => changedFraction([])).toThrow();
  });

  it('score filter floors', () => {
    const objs = [{ class: 'ship', score: 0.8 }, { class: 'ship', score: 0.2 }];
    expect(filterByScore(objs, 0.5)).toHaveLength(1);
    expect(() => filterByScore(objs, 1.5)).toThrow();
  });
});
