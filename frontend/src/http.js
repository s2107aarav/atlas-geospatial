import axios from 'axios';

export const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';
const SESSION_KEY = 'atlas-api-key';

export function setSessionApiKey(key) {
  globalThis.sessionStorage.setItem(SESSION_KEY, key);
}

function apiKey() {
  try { return globalThis.sessionStorage?.getItem(SESSION_KEY) || import.meta.env.VITE_API_KEY || ''; }
  catch { return import.meta.env.VITE_API_KEY || ''; }
}

// Only attach the configured key to this application's API, never to collectors
// or arbitrary external URLs supplied in evidence.
export function isApiUrl(input) {
  const origin = globalThis.location?.origin || 'http://localhost';
  const base = new URL(API_BASE, origin);
  const url = new URL(input instanceof Request ? input.url : String(input), origin);
  const path = base.pathname.replace(/\/$/, '');
  return url.origin === base.origin && (url.pathname === path || url.pathname.startsWith(`${path}/`));
}

export function apiFetch(input, init = {}) {
  const headers = new Headers(input instanceof Request ? input.headers : undefined);
  new Headers(init.headers).forEach((value, key) => headers.set(key, value));
  const key = apiKey();
  if (key && isApiUrl(input)) headers.set('X-API-Key', key);
  return globalThis.fetch(input, { ...init, headers });
}

export const apiClient = axios.create({ timeout: 30000 });
apiClient.interceptors.request.use(config => {
  const key = apiKey();
  if (key && isApiUrl(config.url)) config.headers.set('X-API-Key', key);
  return config;
});

export function parseEventBlock(block) {
  let type = 'message';
  const data = [];
  for (const line of block.split('\n')) {
    if (line.startsWith(':')) continue;
    const colon = line.indexOf(':');
    const field = colon < 0 ? line : line.slice(0, colon);
    const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
    if (field === 'event') type = value;
    if (field === 'data') data.push(value);
  }
  return data.length ? { type, data: data.join('\n') } : null;
}

// EventSource-compatible API over fetch: native EventSource cannot send API
// headers. Owners control retry/backoff and close the stream on cleanup.
export class ApiEventSource {
  constructor(url) {
    this.controller = new AbortController();
    this.listeners = new Map();
    this.read(url);
  }
  addEventListener(type, callback) {
    if (!this.listeners.has(type)) this.listeners.set(type, new Set());
    this.listeners.get(type).add(callback);
  }
  close() { this.controller.abort(); }
  async read(url) {
    let reader;
    try {
      const response = await apiFetch(url, {
        headers: { Accept: 'text/event-stream' }, signal: this.controller.signal,
      });
      if (!response.ok) {
        const error = new Error(`Live updates unavailable (HTTP ${response.status})`);
        error.status = response.status;
        throw error;
      }
      if (!response.body || !response.headers.get('content-type')?.includes('text/event-stream')) {
        throw new Error('Expected a live event stream');
      }
      this.onopen?.();
      reader = response.body.getReader();
      const decoder = new TextDecoder();
      let pending = '';
      let carriageReturn = false;
      while (!this.controller.signal.aborted) {
        const { value, done } = await reader.read();
        if (done) throw new Error('Live stream ended');
        let chunk = decoder.decode(value, { stream: true });
        if (carriageReturn && chunk.startsWith('\n')) chunk = chunk.slice(1);
        carriageReturn = chunk.endsWith('\r');
        pending += chunk.replace(/\r\n?/g, '\n');
        let boundary;
        while ((boundary = pending.indexOf('\n\n')) >= 0) {
          const event = parseEventBlock(pending.slice(0, boundary));
          pending = pending.slice(boundary + 2);
          if (event) for (const callback of this.listeners.get(event.type) || []) callback(event);
        }
      }
    } catch (error) {
      if (!this.controller.signal.aborted) this.onerror?.(error);
    } finally {
      reader?.releaseLock();
    }
  }
}
