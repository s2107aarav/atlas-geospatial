import { it, expect } from 'vitest';
import { createTaskId } from './taskId';
import { spectralAngleDegrees } from './spectral';
it('creates an RFC 4122 v4 UUID without randomUUID', () => {
  const id = createTaskId({ getRandomValues: bytes => bytes.fill(255) });
  expect(id).toMatch(/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/);
});
it('computes measured spectral angles and refuses missing or zero spectra', () => {
  expect(spectralAngleDegrees([1, 0, 0, 0, 0, 0], [0, 1, 0, 0, 0, 0])).toBe(90);
  expect(spectralAngleDegrees([1, 1, 1, 1, 1, 1], [2, 2, 2, 2, 2, 2])).toBeCloseTo(0, 5);
  expect(spectralAngleDegrees(undefined, [1, 2])).toBeNull();
  expect(spectralAngleDegrees([0, 0, 0, 0, 0, 0], [1, 1, 1, 1, 1, 1])).toBeNull();
});
