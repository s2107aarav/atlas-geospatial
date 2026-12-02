const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

export function getImageUrl(filename) {
  const segments = String(filename || '').split('/').filter(Boolean);
  return `${API_BASE}/image/${segments.map(encodeURIComponent).join('/')}`;
}

export function getTifUrl(filename) {
  const segments = String(filename || '').split('/').filter(Boolean);
  return `${API_BASE}/tif/${segments.map(encodeURIComponent).join('/')}`;
}

export function getQueryImageUrl(taskId) {
  return `${API_BASE}/query-image/${encodeURIComponent(taskId)}`;
}
