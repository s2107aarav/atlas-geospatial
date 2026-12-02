import { useCallback, useEffect, useState } from 'react';
import { apiClient as axios } from '../http';
import { Button, Card, EmptyState, inputCls } from './ui';

// Standing queries — alert when new product meets criteria.
export default function Watches({ apiBase }) {
  const [items, setItems] = useState([]);
  const [form, setForm] = useState({ name: '', minLat: '', maxLat: '', minLon: '', maxLon: '' });
  const [error, setError] = useState(null);
  const [loading, setLoading] = useState(true);
  const [creating, setCreating] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const load = useCallback(async () => {
    try {
      const r = await axios.get(`${apiBase}/watches`);
      setItems(Array.isArray(r.data) ? r.data : []);
      setLoaded(true);
      setError(null);
    } catch (err) {
      setError(err.response?.data?.error || 'Could not load watches. Check the service connection and retry.');
    } finally { setLoading(false); }
  }, [apiBase]);
  useEffect(() => {
    let active = true;
    const loadOnMount = async () => {
      try {
        const r = await axios.get(`${apiBase}/watches`);
        if (!active) return;
        setItems(Array.isArray(r.data) ? r.data : []);
        setLoaded(true);
      } catch (err) {
        if (active) setError(err.response?.data?.error || 'Could not load watches. Check the service connection and retry.');
      } finally { if (active) setLoading(false); }
    };
    loadOnMount();
    return () => { active = false; };
  }, [apiBase]);
  const create = async () => {
    if (creating) return;
    const nums = {
      minLat: Number(form.minLat), maxLat: Number(form.maxLat),
      minLon: Number(form.minLon), maxLon: Number(form.maxLon),
    };
    if (['minLat', 'maxLat', 'minLon', 'maxLon'].some(key => !form[key].trim()) || Object.values(nums).some((n) => !Number.isFinite(n))) {
      setError('All four bounds must be numbers.');
      return;
    }
    if (nums.minLat < -90 || nums.maxLat > 90 || nums.minLon < -180 || nums.maxLon > 180) {
      setError('Latitude must be between −90 and 90; longitude between −180 and 180.');
      return;
    }
    if (nums.minLat >= nums.maxLat || nums.minLon >= nums.maxLon) {
      setError('Each minimum bound must be smaller than its maximum.');
      return;
    }
    setError(null);
    setCreating(true);
    try {
      await axios.post(`${apiBase}/watches`, { name: form.name.trim() || 'watch', ...nums });
      setForm({ name: '', minLat: '', maxLat: '', minLon: '', maxLon: '' });
      await load();
    } catch (err) { setError(err.response?.data?.error || 'Watch creation failed.'); }
    finally { setCreating(false); }
  };
  return (
    <Card
      title="Standing queries"
      description="Save a geographic collection area. Automated alert delivery is not connected yet."
    >
      <div className="flex flex-wrap gap-2 mb-3">
        <input maxLength={128} value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} placeholder="Name" aria-label="Watch name" className={`${inputCls} w-32`} />
        <input value={form.minLat} onChange={e => setForm({ ...form, minLat: e.target.value })} placeholder="Min lat" aria-label="Min latitude" inputMode="decimal" className={`${inputCls} w-24`} />
        <input value={form.maxLat} onChange={e => setForm({ ...form, maxLat: e.target.value })} placeholder="Max lat" aria-label="Max latitude" inputMode="decimal" className={`${inputCls} w-24`} />
        <input value={form.minLon} onChange={e => setForm({ ...form, minLon: e.target.value })} placeholder="Min lon" aria-label="Min longitude" inputMode="decimal" className={`${inputCls} w-24`} />
        <input value={form.maxLon} onChange={e => setForm({ ...form, maxLon: e.target.value })} placeholder="Max lon" aria-label="Max longitude" inputMode="decimal" className={`${inputCls} w-24`} />
        <Button variant="primary" onClick={create} disabled={creating}>{creating ? 'Saving…' : 'Create watch'}</Button>
      </div>
      {error && <div role="alert" className="text-xs text-tactical-danger mb-2">{error} <Button onClick={load}>Retry loading</Button></div>}
      {loading ? <p role="status" className="text-xs text-tactical-muted">Loading watches…</p> : !loaded ? null : items.length === 0 ? (
        <EmptyState>No watches yet.</EmptyState>
      ) : (
        <ul className="text-[13px] flex flex-col border border-tactical-border rounded">
          {items.map((w) => (
            <li key={w.id} className="px-2 py-1.5 border-b border-tactical-border flex items-center gap-2">
              <span className="text-tactical-text font-medium">{w.name || 'watch'}</span>
              <span className="text-tactical-muted font-mono text-[11px]">
                [{w.minLat}, {w.maxLat}] × [{w.minLon}, {w.maxLon}]
              </span>
              <span className="text-tactical-muted ml-auto">{w.active === false ? 'paused' : 'active'}</span>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
