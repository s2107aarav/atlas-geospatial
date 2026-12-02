export function spectralAngleDegrees(query, target) {
  if (![query, target].every(values => Array.isArray(values) && values.length === 6
      && values.every(value => typeof value === 'number' && Number.isFinite(value)))) return null;
  const norm = values => Math.hypot(...values);
  const denominator = norm(query) * norm(target);
  if (denominator === 0) return null;
  const dot = query.reduce((total, value, index) => total + value * target[index], 0);
  return Math.acos(Math.max(-1, Math.min(1, dot / denominator))) * 180 / Math.PI;
}
