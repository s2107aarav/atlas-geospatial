import { describe, it, expect } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * Discipline charter enforcement (D1/D3/D5/D8/D10).
 * These patterns are banned from component source. Test files are excluded
 * from the sweep (they must be allowed to name the banned strings).
 * Legitimate exceptions:
 * - font-mono: allowed ONLY for data (ids, hashes, coords, logs, code).
 *   Prose/label containers must not use it — enforced by review, not here.
 * - animate-spin: allowed ONLY for genuine loading indicators.
 */
const BANNED = [
  'tracking-widest',
  'tracking-wider',
  'text-[8px]',
  'text-[9px]',
  'animate-ping',
  'animate-pulse',
  'shadow-[0_0',
  'bg-black/20',
  'bg-black/30',
  'bg-black/40',
  'bg-black/50',
  'bg-black/70',
  'bg-black/80',
  'bg-black/85',
  'bg-black/90',
  // NOTE: bg-black/60 is allowed ONLY for modal scrims (fixed inset-0
  // backdrop). Solid bg-black is the media bezel. Everything else
  // translucent-black is banned — use flat panel tokens.
];

// Pictographs + misc symbols only. Geometric/status glyphs (✓ ✗ ✕ ● ○ ‹ › · Δ ≥)
// are legitimate interface marks and are allowed.
const EMOJI = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{26FF}\u{2B00}-\u{2BFF}]/u;

function sources() {
  const __dirname = path.dirname(fileURLToPath(import.meta.url));
  const root = path.join(__dirname, '..');
  const out = [];
  const walk = (dir) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) { walk(p); continue; }
      if (!/\.(jsx|js)$/.test(e.name)) continue;
      if (e.name.endsWith('.test.js')) continue;
      out.push(p);
    }
  };
  walk(path.join(root, 'components'));
  for (const f of ['App.jsx', 'api.js', 'icons.js']) {
    const p = path.join(root, f);
    if (fs.existsSync(p)) out.push(p);
  }
  return out;
}

describe('UI discipline charter', () => {
  it('contains none of the banned gimmick patterns', () => {
    const offenders = [];
    for (const file of sources()) {
      const src = fs.readFileSync(file, 'utf8');
      for (const pat of BANNED) {
        if (src.includes(pat)) offenders.push(`${path.basename(file)}: ${pat}`);
      }
    }
    expect(offenders).toEqual([]);
  });

  it('contains no emoji in UI chrome', () => {
    const offenders = sources().filter((f) => EMOJI.test(fs.readFileSync(f, 'utf8')));
    expect(offenders.map((f) => path.basename(f))).toEqual([]);
  });
});
