import React, { useCallback, useEffect, useState } from 'react';
import { PageHeader } from '../../components/layout/PageHeader';
import { useToast } from '../../context/ToastContext';
import { BarList, Card, Stat } from '../../components/charts/Charts';
import { Pager } from '../../components/common/Pager';

const API = import.meta.env.VITE_API_BASE || '/api/v1';
const h = (json = false): HeadersInit => ({ Authorization: `Bearer ${localStorage.getItem('devicelens_token') || ''}`, ...(json ? { 'Content-Type': 'application/json' } : {}) });
const get = async <T,>(p: string): Promise<T> => (await fetch(API + p, { headers: h() })).json();
const send = async <T,>(m: string, p: string, b?: unknown): Promise<T> => (await fetch(API + p, { method: m, headers: h(true), body: b ? JSON.stringify(b) : undefined })).json();

interface Metric { key: string; label: string; unit: string; argLabel?: string }
interface Rule { id: string; name: string; metric: string; arg?: string; comparator: 'ABOVE' | 'BELOW'; threshold: number; windowMin: number; severity: string;
  webhookUrl?: string; cooldownMin: number; enabled: boolean; lastValue?: number; lastEval?: string }
interface Incident { id: string; status: string; openedAt: string; resolvedAt?: string; peakValue: number; lastValue: number; ackBy?: string; note?: string;
  rule: string; severity: string; metric: string; arg?: string; comparator: string; threshold: number }

const sevClass = (s: string) => (s === 'CRITICAL' || s === 'HIGH' ? 'bad' : s === 'MEDIUM' ? 'warn' : '');
const num = (v?: number) => (v === undefined || v === null ? '—' : Math.abs(v) < 1 && v !== 0 ? v.toFixed(3) : v.toLocaleString(undefined, { maximumFractionDigits: 1 }));
const when = (t?: string) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—');

const empty: Partial<Rule> = { name: '', metric: 'events_by_type', arg: 'SIM_SWAP', comparator: 'ABOVE', threshold: 100, windowMin: 60, severity: 'HIGH', cooldownMin: 30, enabled: true };

export const AlertsPage: React.FC = () => {
  const { addToast } = useToast();
  const [incidents, setIncidents] = useState<Incident[]>([]);
  const [rules, setRules] = useState<Rule[]>([]);
  const [metrics, setMetrics] = useState<Metric[]>([]);
  const [edit, setEdit] = useState<Partial<Rule> | null>(null);
  const [testValue, setTestValue] = useState<number | null>(null);
  const [hist, setHist] = useState<Incident[]>([]);
  const [histPage, setHistPage] = useState(0);
  const [histTotal, setHistTotal] = useState(0);
  const loadHist = useCallback(() => {
    fetch(`${API}/alerts/incidents?page=${histPage}&size=25`, { headers: h() })
      .then(async r => { setHistTotal(Number(r.headers.get('X-Total-Count') || 0)); setHist(await r.json()); })
      .catch(() => undefined);
  }, [histPage]);
  useEffect(() => {
    loadHist();
    const t = setInterval(() => { if (!document.hidden) loadHist(); }, 30000);
    return () => clearInterval(t);
  }, [loadHist]);

  const load = useCallback(() => {
    get<Incident[]>('/alerts/incidents?limit=100').then(setIncidents).catch(() => undefined);
    get<Rule[]>('/alerts/rules').then(setRules).catch(() => undefined);
  }, []);
  useEffect(() => {
    load();
    get<Metric[]>('/alerts/metrics').then(setMetrics).catch(() => undefined);
    const t = setInterval(() => { if (!document.hidden) load(); }, 30000);
    return () => clearInterval(t);
  }, [load]);

  const open = incidents.filter(i => i.status !== 'RESOLVED');
  const metricOf = (k?: string) => metrics.find(m => m.key === k);

  const test = async () => {
    if (!edit?.metric) return;
    const r = await get<{ value: number }>(`/alerts/test?metric=${edit.metric}&windowMin=${edit.windowMin || 60}${edit.arg ? `&arg=${encodeURIComponent(edit.arg)}` : ''}`);
    setTestValue(r.value);
  };
  const save = async () => {
    if (!edit) return;
    const body = { ...edit, arg: metricOf(edit.metric)?.argLabel ? edit.arg : undefined };
    const r = await fetch(API + (edit.id ? `/alerts/rules/${edit.id}` : '/alerts/rules'), { method: edit.id ? 'PUT' : 'POST', headers: h(true), body: JSON.stringify(body) });
    if (!r.ok) {
      addToast({ type: 'error', title: 'Rule not saved', message: (await r.json().catch(() => ({}))).detail || String(r.status) });
      return;
    }
    addToast({ type: 'success', title: 'Alert rule saved', message: String(edit.name) });
    setEdit(null);
    load();
  };

  return (
    <div>
      <PageHeader breadcrumbs={[{ label: 'Operate' }, { label: 'Alerts' }]} title="Alerts"
        subtitle="Incidents raised by alert rules on fraud, ingest, identity and EIR health. Evaluated every minute."
        badges={<span className={`chip ${open.length ? 'bad' : 'ok'}`}><i />{open.length ? `${open.length} open` : 'All clear'}</span>}
        actions={<>
          <button className="btn" onClick={async () => { await send('POST', '/alerts/evaluate'); load(); loadHist(); }}>Evaluate now</button>
          <button className="btn pri" onClick={() => { setEdit({ ...empty }); setTestValue(null); }}>New rule</button>
        </>} />

      {/* open incidents first, as cards: what needs a human now */}
      {open.length > 0 && (
        <div className="g" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))', gap: 12, marginTop: 16 }}>
          {open.map(i => (
            <div key={i.id} className="panel" style={{ padding: '14px 16px', borderColor: `color-mix(in srgb, var(--${sevClass(i.severity) || 'line2'}) 45%, var(--line2))` }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                <span className={`chip sm ${sevClass(i.severity)}`}><i />{i.severity.toLowerCase()}</span>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>open since {when(i.openedAt).slice(11)}</span>
              </div>
              <div style={{ fontWeight: 600, color: 'var(--fg)', marginTop: 10 }}>{i.rule}{i.arg ? <span style={{ color: 'var(--mut)', fontWeight: 400 }}> · {i.arg}</span> : ''}</div>
              <div style={{ display: 'flex', alignItems: 'baseline', gap: 8, marginTop: 6 }}>
                <span className="metric" style={{ fontSize: 26 }}>{num(i.lastValue)}</span>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>{i.comparator === 'ABOVE' ? 'above' : 'below'} {num(i.threshold)} · peak {num(i.peakValue)}</span>
              </div>
              <div style={{ display: 'flex', gap: 6, marginTop: 12 }}>
                {i.status === 'OPEN'
                  ? <button className="btn sm pri" onClick={async () => { await send('POST', `/alerts/incidents/${i.id}/ack`, {}); load(); loadHist(); }}>Acknowledge</button>
                  : <span className="chip sm warn">acknowledged{i.ackBy ? ` by ${i.ackBy}` : ''}</span>}
              </div>
            </div>
          ))}
        </div>
      )}

      {incidents.length > 0 && (() => {
        const week = incidents.filter(i => Date.now() - Date.parse(i.openedAt) < 7 * 86400000);
        const byRule = new Map<string, number>();
        week.forEach(i => byRule.set(i.rule, (byRule.get(i.rule) || 0) + 1));
        const resolved = week.filter(i => i.resolvedAt);
        const mttr = resolved.length ? resolved.reduce((a, i) => a + (Date.parse(i.resolvedAt!) - Date.parse(i.openedAt)), 0) / resolved.length / 60000 : null;
        return (
          <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1.6fr)', gap: 12, marginTop: 12 }}>
            <div className="g" style={{ gridTemplateColumns: '1fr 1fr', gap: 12 }}>
              <Stat label="Incidents · 7 days" value={String(week.length)} note={`${open.length} open now`} tone={open.length ? 'bad' : 'ok'} />
              <Stat label="Mean time to resolve" value={mttr == null ? '—' : mttr < 90 ? `${Math.round(mttr)} min` : `${(mttr / 60).toFixed(1)} h`} note="resolved incidents, 7 days" />
              <Stat label="Rules enabled" value={`${rules.filter(r => r.enabled).length}/${rules.length}`} note="evaluated every minute" />
              <Stat label="Critical · 7 days" value={String(week.filter(i => i.severity === 'CRITICAL').length)} note="ingest and EIR health" tone={week.some(i => i.severity === 'CRITICAL') ? 'bad' : 'ok'} />
            </div>
            <Card title="Incidents by rule" sub="Last 7 days">
              <BarList data={[...byRule.entries()].map(([label, value]) => ({ label, value }))} color="var(--c8)" />
            </Card>
          </div>
        );
      })()}

      <div className="panel" style={{ padding: 16, marginTop: 16, overflowX: 'auto' }}>
        <div className="eyebrow" style={{ marginBottom: 8 }}>Incident history</div>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13 }}>
          <thead><tr>{['Severity', 'Rule', 'Value (peak)', 'Threshold', 'Opened', 'Status', ''].map(x => <th key={x} style={{ textAlign: 'left', padding: 6 }}>{x}</th>)}</tr></thead>
          <tbody>{hist.map(i => (
            <tr key={i.id} style={{ borderTop: '1px solid var(--line)', opacity: i.status === 'RESOLVED' ? 0.6 : 1 }}>
              <td style={{ padding: 6 }}><span className={`chip ${sevClass(i.severity)}`}><i />{i.severity}</span></td>
              <td style={{ padding: 6 }}>{i.rule}{i.arg ? <span style={{ color: 'var(--mut)' }}> · {i.arg}</span> : null}</td>
              <td className="mono" style={{ padding: 6 }}>{num(i.lastValue)} ({num(i.peakValue)})</td>
              <td className="mono" style={{ padding: 6 }}>{i.comparator === 'ABOVE' ? '>' : '<'} {num(i.threshold)}</td>
              <td className="mono" style={{ padding: 6 }}>{when(i.openedAt)}</td>
              <td style={{ padding: 6 }}>{i.status === 'RESOLVED' ? `resolved ${when(i.resolvedAt)}` : i.status === 'ACKNOWLEDGED' ? `acknowledged by ${i.ackBy}` : 'open'}</td>
              <td style={{ padding: 6 }}>{i.status === 'OPEN' && <button className="btn sm" onClick={async () => { await send('POST', `/alerts/incidents/${i.id}/ack`, {}); load(); loadHist(); }}>Acknowledge</button>}</td>
            </tr>
          ))}</tbody>
        </table>
        <Pager page={histPage} size={25} total={histTotal} onPage={setHistPage} />
        {incidents.length === 0 && <div style={{ padding: 16, color: 'var(--mut)' }}>No incidents. Rules are evaluated every minute.</div>}
      </div>

      <div className="panel" style={{ padding: 16, marginTop: 16, overflowX: 'auto' }}>
        <div className="eyebrow" style={{ marginBottom: 8 }}>Rules</div>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13 }}>
          <thead><tr>{['Rule', 'Watches', 'Condition', 'Now', 'Notify', 'On', ''].map(x => <th key={x} style={{ textAlign: 'left', padding: 6 }}>{x}</th>)}</tr></thead>
          <tbody>{rules.map(r => (
            <tr key={r.id} style={{ borderTop: '1px solid var(--line)' }}>
              <td style={{ padding: 6 }}><span className={`chip ${sevClass(r.severity)}`}><i />{r.severity}</span> {r.name}</td>
              <td style={{ padding: 6, color: 'var(--mut)' }}>{metricOf(r.metric)?.label || r.metric}{r.arg ? ` · ${r.arg}` : ''}</td>
              <td className="mono" style={{ padding: 6 }}>{r.comparator === 'ABOVE' ? '>' : '<'} {num(r.threshold)} over {r.windowMin} min</td>
              <td className="mono" style={{ padding: 6 }}>{num(r.lastValue)}</td>
              <td style={{ padding: 6 }}>{r.webhookUrl ? 'webhook' : 'console only'}</td>
              <td style={{ padding: 6 }}>{r.enabled ? 'yes' : 'no'}</td>
              <td style={{ padding: 6 }}><button className="btn sm" onClick={() => { setEdit({ ...r }); setTestValue(null); }}>Edit</button></td>
            </tr>
          ))}</tbody>
        </table>
      </div>

      {edit && (
        <div className="panel" style={{ padding: 16, marginTop: 16 }}>
          <div className="eyebrow" style={{ marginBottom: 10 }}>{edit.id ? 'Edit rule' : 'New rule'}</div>
          <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'end' }}>
            <div className="form-group" style={{ minWidth: 220 }}><label>Name</label>
              <input className="input-text" value={edit.name || ''} onChange={e => setEdit({ ...edit, name: e.target.value })} /></div>
            <div className="form-group" style={{ minWidth: 260 }}><label>Watch</label>
              <select className="input-text" value={edit.metric} onChange={e => setEdit({ ...edit, metric: e.target.value })}>
                {metrics.map(m => <option key={m.key} value={m.key}>{m.label}</option>)}</select></div>
            {metricOf(edit.metric)?.argLabel && (
              <div className="form-group"><label>{metricOf(edit.metric)?.argLabel}</label>
                <input className="input-text mono" value={edit.arg || ''} onChange={e => setEdit({ ...edit, arg: e.target.value })} /></div>)}
            <div className="form-group"><label>Alert when</label>
              <select className="input-text" value={edit.comparator} onChange={e => setEdit({ ...edit, comparator: e.target.value as Rule['comparator'] })}>
                <option value="ABOVE">above</option><option value="BELOW">below</option></select></div>
            <div className="form-group"><label>Threshold ({metricOf(edit.metric)?.unit})</label>
              <input className="input-text mono" type="number" value={edit.threshold ?? 0} onChange={e => setEdit({ ...edit, threshold: Number(e.target.value) })} /></div>
            <div className="form-group"><label>Window (min)</label>
              <input className="input-text mono" type="number" value={edit.windowMin ?? 60} onChange={e => setEdit({ ...edit, windowMin: Number(e.target.value) })} /></div>
            <div className="form-group"><label>Severity</label>
              <select className="input-text" value={edit.severity} onChange={e => setEdit({ ...edit, severity: e.target.value })}>
                {['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'].map(s => <option key={s}>{s}</option>)}</select></div>
            <div className="form-group" style={{ minWidth: 280 }}><label>Webhook (optional, signed)</label>
              <input className="input-text mono" placeholder="https://noc.example/hooks/devicelens" value={edit.webhookUrl || ''} onChange={e => setEdit({ ...edit, webhookUrl: e.target.value })} /></div>
            <label style={{ display: 'flex', gap: 6, alignItems: 'center' }}><input type="checkbox" checked={edit.enabled !== false} onChange={e => setEdit({ ...edit, enabled: e.target.checked })} /> enabled</label>
          </div>
          <div style={{ display: 'flex', gap: 8, marginTop: 12, alignItems: 'center' }}>
            <button className="btn" onClick={test}>Test: current value</button>
            {testValue !== null && <span className="mono">now {num(testValue)} {metricOf(edit.metric)?.unit}</span>}
            <span style={{ flex: 1 }} />
            <button className="btn" onClick={() => setEdit(null)}>Cancel</button>
            {edit.id && <button className="btn" onClick={async () => { await send('DELETE', `/alerts/rules/${edit.id}`); setEdit(null); load(); }}>Delete</button>}
            <button className="btn pri" onClick={save}>Save rule</button>
          </div>
        </div>
      )}
    </div>
  );
};
