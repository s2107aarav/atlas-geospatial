import { describe, it, expect } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * Discipline charter D9: contrast floors are machine-checked.
 * Token hex values mirror frontend/src/index.css — keep in sync.
 * If you change a token, update both files together.
 */
const THEMES = {
  light: {
    text: '#24382f', muted: '#66736a', canvas: '#f5f5f0', card: '#ffffff',
    accent: '#27634b', success: '#26714b', warning: '#8a5a00', danger: '#b3261e',
  },
  dark: {
    text: '#e3ebe3', muted: '#a0b0a5', canvas: '#131e1a', card: '#1b2a23',
    accent: '#9bcbae', success: '#84ce9c', warning: '#e0bc6c', danger: '#fa9d94',
  },
};

function lum(hex) {
  const c = hex.replace('#', '');
  const f = (i) => {
    const v = parseInt(c.slice(i, i + 2), 16) / 255;
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * f(0) + 0.7152 * f(2) + 0.0722 * f(4);
}

function ratio(a, b) {
  const [hi, lo] = [lum(a), lum(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

describe('theme token discipline', () => {
  for (const [name, t] of Object.entries(THEMES)) {
    it(`${name}: body text contrast >= 4.5`, () => {
      expect(ratio(t.text, t.canvas)).toBeGreaterThanOrEqual(4.5);
      expect(ratio(t.text, t.card)).toBeGreaterThanOrEqual(4.5);
    });
    it(`${name}: muted text contrast >= 4.5`, () => {
      expect(ratio(t.muted, t.canvas)).toBeGreaterThanOrEqual(4.5);
      expect(ratio(t.muted, t.card)).toBeGreaterThanOrEqual(4.5);
    });
    it(`${name}: accent as text on card >= 3`, () => {
      expect(ratio(t.accent, t.card)).toBeGreaterThanOrEqual(3);
    });
    it(`${name}: status colors as text on card >= 3`, () => {
      for (const k of ['success', 'warning', 'danger']) {
        expect(ratio(t[k], t.card)).toBeGreaterThanOrEqual(3);
      }
    });
  }

  it('index.css defines every token the test mirrors', () => {
    const __dirname = path.dirname(fileURLToPath(import.meta.url));
    const css = fs.readFileSync(path.join(__dirname, '../index.css'), 'utf8');
    for (const t of Object.values(THEMES)) {
      for (const hex of Object.values(t)) {
        expect(css.toLowerCase()).toContain(hex.toLowerCase());
      }
    }
  });

  it('banned gimmick CSS stays deleted', () => {
    const __dirname = path.dirname(fileURLToPath(import.meta.url));
    const css = fs.readFileSync(path.join(__dirname, '../index.css'), 'utf8');
    for (const banned of ['space-bg', 'stars-svg', 'slow-comet', 'moveStars',
      'float-', 'constellation', 'animate-ping']) {
      expect(css).not.toMatch(banned);
    }
    expect(css).not.toMatch(/scrollbar-width:\s*none/);
  });
});
