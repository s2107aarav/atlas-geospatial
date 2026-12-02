import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';

let apiFetch, isApiUrl, parseEventBlock, ApiEventSource;
beforeEach(async () => {
  vi.stubEnv('VITE_API_URL', '/api/v1/intelligence');
  ({ apiFetch, isApiUrl, parseEventBlock, ApiEventSource } = await import('./http'));
});

afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); vi.resetModules(); });

describe('API request boundaries', () => {
  it('matches API paths without matching lookalike URLs', () => {
    expect(isApiUrl('/api/v1/intelligence/upload')).toBe(true);
    expect(isApiUrl('/api/v1/intelligence-malicious')).toBe(false);
    expect(isApiUrl('https://other.example/api/v1/intelligence/upload')).toBe(false);
  });
  it('authenticates the configured absolute API without exposing the key to the frontend origin', async () => {
    vi.stubEnv('VITE_API_URL', 'http://localhost:8080/api/v1/intelligence');
    vi.stubEnv('VITE_API_KEY', 'test-key');
    vi.resetModules();
    const { apiFetch: securedFetch, isApiUrl: configuredApiUrl } = await import('./http');
    const fetch = vi.fn().mockResolvedValue(new Response('{}'));
    vi.stubGlobal('fetch', fetch);
    expect(configuredApiUrl('http://localhost:8080/api/v1/intelligence/upload')).toBe(true);
    expect(configuredApiUrl('/api/v1/intelligence/upload')).toBe(false);
    expect(configuredApiUrl('http://localhost:8080/api/v1/intelligence-malicious')).toBe(false);
    await securedFetch('http://localhost:8080/api/v1/intelligence/upload');
    expect(fetch.mock.calls[0][1].headers.get('X-API-Key')).toBe('test-key');
    await securedFetch('/api/v1/intelligence/upload');
    expect(fetch.mock.calls[1][1].headers.has('X-API-Key')).toBe(false);
  });
  it('preserves custom request headers', async () => {
    const fetch = vi.fn().mockResolvedValue(new Response('{}'));
    vi.stubGlobal('fetch', fetch);
    await apiFetch('/api/v1/intelligence/text-search', { headers: { 'Content-Type': 'application/json' } });
    expect(fetch.mock.calls[0][1].headers.get('Content-Type')).toBe('application/json');
  });
  it('authenticates internal fetch and axios requests, never external sources', async () => {
    vi.stubEnv('VITE_API_KEY', 'test-key');
    vi.resetModules();
    const { apiFetch: securedFetch, apiClient } = await import('./http');
    const fetch = vi.fn().mockResolvedValue(new Response('{}'));
    vi.stubGlobal('fetch', fetch);
    await securedFetch('/api/v1/intelligence/upload');
    expect(fetch.mock.calls[0][1].headers.get('X-API-Key')).toBe('test-key');
    await securedFetch('https://other.example/evidence');
    expect(fetch.mock.calls[1][1].headers.has('X-API-Key')).toBe(false);
    let headers;
    await apiClient.get('/api/v1/intelligence/watches', { adapter: async config => {
      headers = config.headers;
      return { data: [], status: 200, statusText: 'OK', headers: {}, config };
    } });
    expect(headers.get('X-API-Key')).toBe('test-key');
  });
});

describe('authenticated event streaming', () => {
  it('parses named events, comments, and multiline payloads', () => {
    expect(parseEventBlock(':heartbeat')).toBe(null);
    expect(parseEventBlock('event: status\ndata: first\ndata: second')).toEqual({type: 'status', data: 'first\nsecond'});
  });
  it('decodes frames split across network chunks and closes cleanly', async () => {
    const encoder = new TextEncoder();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(new ReadableStream({
      start(controller) {
        controller.enqueue(encoder.encode('event: status\r'));
        controller.enqueue(encoder.encode('\ndata: {"status":"COMPLETED"}\r\n\r'));
        controller.enqueue(encoder.encode('\n'));
      },
    }), { headers: { 'Content-Type': 'text/event-stream' } })));
    await new Promise((resolve, reject) => {
      const stream = new ApiEventSource('/api/v1/intelligence/stream');
      stream.onerror = reject;
      stream.addEventListener('status', event => {
        expect(JSON.parse(event.data).status).toBe('COMPLETED');
        stream.close();
        resolve();
      });
    });
  });
});
