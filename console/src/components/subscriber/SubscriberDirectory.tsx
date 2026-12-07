import React, { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api, SubscriberRow } from '../../api/client';
import { PageHeader } from '../layout/PageHeader';

const BINDINGS = ['ALL', 'CONFIRMED', 'PENDING', 'CONFLICT', 'STALE', 'NO_MSISDN'];
const RATS = ['ALL', 'NR', 'EUTRAN', 'UTRAN', 'GERAN'];
const RAT_LABEL: Record<string, string> = { NR: '5G', EUTRAN: '4G', UTRAN: '3G', GERAN: '2G', WLAN: 'Wi-Fi' };

function ago(iso: string | null): string {
  if (!iso) return '—';
  const s = Math.max(0, (Date.now() - Date.parse(iso)) / 1000);
  if (s < 60) return `${Math.round(s)}s ago`;
  if (s < 3600) return `${Math.round(s / 60)}m ago`;
  if (s < 86400) return `${Math.round(s / 3600)}h ago`;
  return `${Math.round(s / 86400)}d ago`;
}

/**
 * The Subscribers list. Server-side filters and keyset pagination (cursor per page, "Next" never re-reads
 * earlier rows), so it stays fast on a 50M-row base. Search is an exact identifier match on indexed columns.
 */
export const SubscriberDirectory: React.FC = () => {
  const navigate = useNavigate();
  const [q, setQ] = useState('');
  const [binding, setBinding] = useState('ALL');
  const [rat, setRat] = useState('ALL');
  const [roaming, setRoaming] = useState('ALL');
  const [brand, setBrand] = useState('');
  const [minChanges, setMinChanges] = useState('');
  const [applied, setApplied] = useState<Record<string, string | number | boolean | undefined>>({});
  const [rows, setRows] = useState<SubscriberRow[]>([]);
  const [cursors, setCursors] = useState<(string | undefined)[]>([undefined]);   // cursor of each visited page
  const [pageIdx, setPageIdx] = useState(0);
  const [next, setNext] = useState<string | null>(null);
  const [total, setTotal] = useState<{ n: number; exact: boolean; capped: boolean } | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [ms, setMs] = useState<number | null>(null);
  const seq = useRef(0);
  const [live, setLive] = useState(true);
  const [fresh, setFresh] = useState<Set<string>>(new Set());
  const seen = useRef<Map<string, string | null>>(new Map());

  const load = useCallback(async (filters: typeof applied, cursor: string | undefined, quiet = false) => {
    const my = ++seq.current;
    if (!quiet) setLoading(true);
    setError(null);
    const t0 = performance.now();
    try {
      const page = await api.listSubscribers(filters, cursor, 50);
      if (my !== seq.current) return;   // a newer request superseded this one
      // rows whose last activity moved since the previous poll flash briefly (live view)
      const changed = new Set<string>();
      if (quiet) {
        page.items.forEach(r => { if (seen.current.get(r.imsi) !== r.lastSeen) changed.add(r.imsi); });
      }
      seen.current = new Map(page.items.map(r => [r.imsi, r.lastSeen]));
      setFresh(changed);
      setRows(page.items);
      setNext(page.nextCursor);
      setTotal({ n: page.total, exact: page.totalExact, capped: page.totalCapped });
      setMs(Math.round(performance.now() - t0));
    } catch (e) {
      if (my === seq.current) setError((e as Error).message);
    } finally {
      if (my === seq.current) setLoading(false);
    }
  }, []);

  useEffect(() => { load(applied, cursors[pageIdx]); }, [applied, pageIdx, cursors, load]);

  // Live: on the first page the list re-polls every 5 s without a loading state (newest activity on top).
  useEffect(() => {
    if (!live || pageIdx !== 0) return;
    const t = window.setInterval(() => { if (!document.hidden) load(applied, undefined, true); }, 5000);
    return () => window.clearInterval(t);
  }, [live, pageIdx, applied, load]);

  const apply = (e?: React.FormEvent) => {
    e?.preventDefault();
    const digits = q.replace(/[+\s]/g, '');
    if (digits && !/^\d{6,20}$/.test(digits)) {
      setError('Search takes MSISDN, IMSI or IMEI digits.');
      return;
    }
    setCursors([undefined]);
    setPageIdx(0);
    setApplied({
      q: digits || undefined,
      binding: binding === 'ALL' ? undefined : binding,
      rat: rat === 'ALL' ? undefined : rat,
      roaming: roaming === 'ALL' ? undefined : roaming === 'YES',
      brand: brand.trim() || undefined,
      minChanges: minChanges ? Number(minChanges) : undefined,
    });
  };

  const goNext = () => {
    if (!next) return;
    setCursors(c => [...c.slice(0, pageIdx + 1), next]);
    setPageIdx(i => i + 1);
  };
  const goPrev = () => setPageIdx(i => Math.max(0, i - 1));

  const totalLabel = total == null ? '' : total.capped ? `${total.n.toLocaleString()}+ match`
    : total.exact ? `${total.n.toLocaleString()} match` : `about ${total.n.toLocaleString()} subscribers`;

  return (
    <div className="rise">
      <style>{`@keyframes dlFresh { from { background: color-mix(in srgb, var(--acc, #4571ff) 22%, transparent); } to { background: transparent; } }
        tr.dl-fresh td { animation: dlFresh 2.4s ease-out; }`}</style>
      <PageHeader title="Subscribers" subtitle="Everyone seen on the network, most recent activity first. Open a row for the full profile." />

      <form onSubmit={apply} className="panel" style={{ padding: '12px 18px', marginTop: 18, display: 'flex', flexWrap: 'wrap', gap: 10, alignItems: 'center' }}>
        <input className="input-text mono" style={{ flex: '1 1 240px', maxWidth: 320 }} placeholder="MSISDN, IMSI or IMEI"
               value={q} onChange={e => setQ(e.target.value)} />
        <select className="input-select" style={{ width: 150, height: 32, fontSize: 12 }} value={binding} onChange={e => setBinding(e.target.value)}>
          {BINDINGS.map(b => <option key={b} value={b}>{b === 'ALL' ? 'Any binding' : b.replace('_', ' ').toLowerCase()}</option>)}
        </select>
        <select className="input-select" style={{ width: 120, height: 32, fontSize: 12 }} value={rat} onChange={e => setRat(e.target.value)}>
          {RATS.map(r => <option key={r} value={r}>{r === 'ALL' ? 'Any radio' : `On ${RAT_LABEL[r]}`}</option>)}
        </select>
        <select className="input-select" style={{ width: 120, height: 32, fontSize: 12 }} value={roaming} onChange={e => setRoaming(e.target.value)}>
          <option value="ALL">Home + roaming</option>
          <option value="NO">Home only</option>
          <option value="YES">Roaming only</option>
        </select>
        <input className="input-text" style={{ width: 130 }} placeholder="Brand" value={brand} onChange={e => setBrand(e.target.value)} />
        <input className="input-text mono" style={{ width: 150 }} type="number" min={1} placeholder="Device changes ≥"
               value={minChanges} onChange={e => setMinChanges(e.target.value)} />
        <button type="submit" className="btn">Apply</button>
      </form>

      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', margin: '14px 2px 8px', fontSize: 12, color: 'var(--mut)' }}>
        <span>{totalLabel}{ms != null && !loading ? ` · page in ${ms} ms` : ''}</span>
        <span style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
          <button type="button" className={`chip sm ${live && pageIdx === 0 ? 'ok' : ''}`} onClick={() => setLive(v => !v)}
                  title="Refresh the first page every 5 seconds" style={{ cursor: 'pointer' }}>
            <i />{live && pageIdx === 0 ? 'Live' : 'Paused'}
          </button>
          <span>Page {pageIdx + 1}</span>
          <button className="btn sm" onClick={goPrev} disabled={pageIdx === 0 || loading}>Previous</button>
          <button className="btn sm" onClick={goNext} disabled={!next || loading}>Next</button>
        </span>
      </div>

      {error && <div className="panel" style={{ padding: 14, color: 'var(--bad, #e5484d)', marginBottom: 10 }}>{error}</div>}

      <div className="panel tbl" style={{ opacity: loading && rows.length ? 0.6 : 1, transition: 'opacity .15s' }}>
        <table className="src-table">
          <thead>
            <tr>
              <th>MSISDN</th><th>IMSI</th><th>Device</th><th>IMEI</th><th>Radio</th><th>Binding</th><th>Changes 12m</th><th>Last seen</th>
            </tr>
          </thead>
          <tbody>
            {loading && rows.length === 0 && Array.from({ length: 10 }).map((_, i) => (
              <tr key={`sk${i}`}>{Array.from({ length: 8 }).map((__, j) => <td key={j}><div className="skeleton" style={{ height: 12, borderRadius: 4, background: 'var(--line, rgba(127,127,127,.15))' }} /></td>)}</tr>
            ))}
            {!loading && rows.length === 0 && !error && (
              <tr><td colSpan={8} style={{ padding: 28, textAlign: 'center', color: 'var(--mut)' }}>
                No subscribers match these filters. Clear a filter, or check Data sources if nothing is arriving.
              </td></tr>
            )}
            {rows.map(r => (
              <tr key={r.imsi} className={fresh.has(r.imsi) ? 'dl-fresh' : undefined} onClick={() => navigate(`/operate/subscribers/${encodeURIComponent(r.imsi)}`)} style={{ cursor: 'pointer' }}>
                <td className="mono" style={{ fontWeight: 600, color: 'var(--fg)' }}>{r.msisdn ? `+${r.msisdn}` : <span style={{ color: 'var(--mut)' }}>none</span>}</td>
                <td className="mono">{r.imsi}</td>
                <td>{r.device || <span style={{ color: 'var(--mut)' }}>{r.tac ? `TAC ${r.tac}` : 'unknown'}</span>}</td>
                <td className="mono">{r.imei || '—'}</td>
                <td>{r.rat && RAT_LABEL[r.rat] ? <span className="chip sm acc">{RAT_LABEL[r.rat]}</span> : '—'}{r.roaming && <span className="chip sm warn" style={{ marginLeft: 4 }}>roaming</span>}</td>
                <td>{r.bindingState ? <span className={`chip sm ${r.bindingState === 'CONFIRMED' ? 'ok' : 'warn'}`}>{r.bindingState.replace('_', ' ').toLowerCase()}</span> : '—'}</td>
                <td className="mono" style={{ color: r.deviceChanges12m >= 3 ? 'var(--warn, #f5a524)' : undefined }}>{r.deviceChanges12m}</td>
                <td title={r.lastSeen || ''}>{ago(r.lastSeen)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
};
