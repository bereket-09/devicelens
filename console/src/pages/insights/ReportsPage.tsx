import React, { useEffect, useMemo, useState } from 'react';
import { PageHeader } from '../../components/layout/PageHeader';
import { useToast } from '../../context/ToastContext';
import { reportsApi, ReportDef, ReportResult, ReportRun, ReportSchedule, ReportColumn } from '../../api/reports';
import { BarList, Columns, Donut, TimeSeries, fmtN, fmtPct } from '../../components/charts/Charts';

const fmt = (v: unknown, c: ReportColumn): string => {
  if (v === null || v === undefined || v === '') return '—';
  if (c.format === 'percent' && typeof v === 'number') return `${(v * 100).toFixed(1)}%`;
  if ((c.format === 'number' || c.format === 'count') && typeof v === 'number') return Number.isInteger(v) ? v.toLocaleString() : v.toLocaleString(undefined, { maximumFractionDigits: 2 });
  if (c.format === 'decimal' && typeof v === 'number') return v.toLocaleString(undefined, { maximumFractionDigits: 2 });
  if (c.format === 'time') return String(v).replace('T', ' ').slice(0, 19);
  return String(v);
};

const NUMERIC = new Set(['number', 'count', 'percent', 'decimal']);

/**
 * Dynamic chart for any report result. Categories: bars, donut or columns; time series: lines, stacked areas
 * or columns. The measure (and, for time series, the series shown) can be changed without re-running.
 */
const ResultChart: React.FC<{ result: ReportResult }> = ({ result: raw }) => {
  // a log with no numeric column (e.g. number recycling) is charted as a count of rows per day / per label
  const result = useMemo<ReportResult>(() => {
    if (raw.columns.some(c => NUMERIC.has(c.format)) || raw.rows.length === 0) return raw;
    const t = raw.columns.find(c => c.format === 'time');
    const key = t ? t.key : raw.columns[0]?.key;
    if (!key) return raw;
    const agg = new Map<string, number>();
    raw.rows.forEach(r => { const k = t ? String(r[key] ?? '').slice(0, 10) : String(r[key] ?? '—'); agg.set(k, (agg.get(k) || 0) + 1); });
    return { ...raw, columns: [{ key, label: t ? 'Day' : (raw.columns[0].label), format: t ? 'time' : 'text' }, { key: '__n', label: 'Rows', format: 'count' }],
      rows: [...agg.entries()].map(([k, n]) => ({ [key]: k, __n: n })), chart: { type: t ? 'line' : 'bar', x: key, y: ['__n'] } };
  }, [raw]);
  const { chart, rows, columns } = result;
  const numeric = columns.filter(c => NUMERIC.has(c.format));
  const timeCol = columns.find(c => c.format === 'time') || columns.find(c => /^(day|date|week|month|hour)$/i.test(c.key));
  const textCol = columns.find(c => c.format === 'text');
  const declaredX = chart && chart.type !== 'none' ? chart.x : null;
  const timeLike = chart?.type === 'line' || chart?.type === 'stacked' || (!declaredX && !!timeCol && !textCol);
  // one distinct time value cannot draw a line: chart the breakdown as categories instead
  const timeKey = declaredX || timeCol?.key;
  const distinctT = timeKey ? new Set(rows.map(r => String(r[timeKey]))).size : 0;
  const isTime = timeLike && distinctT > 1;
  // a label column next to the time column (e.g. model per week) becomes one series per label
  const splitCol = timeLike ? columns.find(c => c.format === 'text' && c.key !== timeKey && !/^(week|day|date|month|hour|year)$/i.test(c.key)) : undefined;
  const xKey = isTime ? (timeKey || null) : (timeLike ? (splitCol?.key || timeKey || null) : (declaredX || textCol?.key || null));
  const defaultY = chart && chart.type !== 'none' && chart.y.length ? chart.y : numeric.slice(0, isTime ? 3 : 1).map(c => c.key);
  const [view, setView] = useState<string>(isTime ? (chart?.type === 'stacked' ? 'stacked' : 'lines') : 'bars');
  const [ys, setYs] = useState<string[]>(defaultY);
  useEffect(() => { setView(isTime ? (chart?.type === 'stacked' ? 'stacked' : 'lines') : 'bars'); setYs(defaultY); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [result.runId]);
  if (!xKey || numeric.length === 0 || rows.length === 0) return null;
  const label = (k: string) => columns.find(c => c.key === k)?.label || k;
  const colOf = (k: string) => columns.find(c => c.key === k)!;
  const fmtV = (k: string) => (v: number) => (colOf(k)?.format === 'percent' ? fmtPct(v) : fmtN(v));
  const views = isTime ? [['lines', 'Lines'], ['stacked', 'Stacked'], ['columns', 'Columns']] : [['bars', 'Bars'], ['donut', 'Donut'], ['columns', 'Columns']];
  const y0 = ys[0] || numeric[0].key;
  const canDonut = colOf(y0)?.format !== 'percent';

  let body: React.ReactNode;
  if (isTime) {
    const xs = Array.from(new Set(rows.map(r => String(r[xKey])))).sort();
    let series = ys.map(k => ({ name: label(k), values: xs.map(xv => rows.filter(r => String(r[xKey]) === xv).reduce((s, r) => s + (Number(r[k]) || 0), 0)) }));
    if (splitCol && ys.length === 1) {
      // top 6 labels by total as their own lines, the rest folded into "Other"
      const tot = new Map<string, number>();
      rows.forEach(r => tot.set(String(r[splitCol.key]), (tot.get(String(r[splitCol.key])) || 0) + (Number(r[y0]) || 0)));
      const top = [...tot.entries()].sort((a, b) => b[1] - a[1]).slice(0, 6).map(e => e[0]);
      const name = (r: Record<string, unknown>) => (top.includes(String(r[splitCol.key])) ? String(r[splitCol.key]) : 'Other');
      const names = [...top, ...(tot.size > top.length ? ['Other'] : [])];
      series = names.map(n => ({ name: n, values: xs.map(xv => rows.filter(r => String(r[xKey]) === xv && name(r) === n).reduce((s, r) => s + (Number(r[y0]) || 0), 0)) }));
    }
    const short = xs.map(x => x.replace('T', ' ').slice(0, 16).replace(/^\d{4}-/, ''));
    body = view === 'columns'
      ? <Columns labels={short} series={series.map((s, i) => ({ ...s, color: undefined, name: s.name }))} stacked={ys.length > 1} format={fmtV(y0)} />
      : <TimeSeries x={short} series={series} stacked={view === 'stacked'} format={fmtV(y0)} />;
  } else {
    const agg = new Map<string, number>();
    rows.forEach(r => agg.set(String(r[xKey] ?? '—'), (agg.get(String(r[xKey] ?? '—')) || 0) + (Number(r[y0]) || 0)));
    const data = [...agg.entries()].map(([label, value]) => ({ label, value })).sort((a, b) => b.value - a.value);
    const total = colOf(y0)?.format === 'percent' ? undefined : data.reduce((s, d) => s + d.value, 0);
    body = view === 'donut' && canDonut ? <Donut data={data} centerLabel={label(y0).toLowerCase()} size={190} />
      : view === 'columns' ? <Columns labels={data.slice(0, 20).map(d => d.label.slice(0, 14))} series={[{ name: label(y0), values: data.slice(0, 20).map(d => d.value) }]} format={fmtV(y0)} />
      : <BarList data={data} total={total} max={15} format={fmtV(y0)} />;
  }

  return (
    <div className="panel" style={{ padding: '14px 16px', marginTop: 8 }}>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center', marginBottom: 12 }}>
        {views.filter(([v]) => v !== 'donut' || canDonut).map(([v, l]) => (
          <button key={v} className={`chip sm ${view === v ? 'acc' : ''}`} style={{ cursor: 'pointer' }} onClick={() => setView(v)}>{l}</button>
        ))}
        <span style={{ flex: 1 }} />
        {isTime ? numeric.map(c => (
          <label key={c.key} style={{ fontSize: 12, color: 'var(--mut)', display: 'inline-flex', gap: 5, alignItems: 'center' }}>
            <input type="checkbox" checked={ys.includes(c.key)} onChange={e => setYs(e.target.checked ? [...ys, c.key] : ys.filter(k => k !== c.key).length ? ys.filter(k => k !== c.key) : ys)} />{c.label}
          </label>
        )) : numeric.length > 1 && (
          <select className="input-select" style={{ height: 28, fontSize: 12 }} value={y0} onChange={e => setYs([e.target.value])}>
            {numeric.map(c => <option key={c.key} value={c.key}>{c.label}</option>)}
          </select>
        )}
      </div>
      {body}
    </div>
  );
};

/** Headline numbers: row count, totals of the counted columns, and the leading entry with its share. */
const ResultSummary: React.FC<{ result: ReportResult }> = ({ result }) => {
  const TIMEISH = /^(week|day|date|month|hour|year)$/i;
  const label = result.columns.find(c => c.format === 'text' && !TIMEISH.test(c.key)) || result.columns.find(c => c.format === 'text');
  const main = result.columns.find(c => c.format === 'number' || c.format === 'count');
  const totals = result.columns.filter(c => c.format === 'number' && result.summary[c.key] !== undefined).slice(0, 3);
  const lead = label && main && result.rows.length ? [...result.rows].sort((a, b) => (Number(b[main.key]) || 0) - (Number(a[main.key]) || 0))[0] : null;
  const leadTotal = main ? result.rows.reduce((s, r) => s + (Number(r[main.key]) || 0), 0) : 0;
  return (
    <div className="g" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 10, margin: '12px 0' }}>
      <div className="panel" style={{ padding: '12px 14px' }}><div className="eyebrow">Rows</div><div className="metric" style={{ fontSize: 24, marginTop: 4 }}>{result.rows.length.toLocaleString()}</div></div>
      {totals.map(c => (
        <div key={c.key} className="panel" style={{ padding: '12px 14px' }}><div className="eyebrow">{c.label} · total</div>
          <div className="metric" style={{ fontSize: 24, marginTop: 4 }}>{fmtN(Number(result.summary[c.key]))}</div></div>
      ))}
      {lead && label && main && (
        <div className="panel" style={{ padding: '12px 14px', minWidth: 0 }}><div className="eyebrow">Top {label.label.toLowerCase()}</div>
          <div style={{ font: '600 16px var(--f)', marginTop: 6, color: 'var(--fg)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{String(lead[label.key])}</div>
          <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>{fmtN(Number(lead[main.key]) || 0)} {main.label.toLowerCase()}{leadTotal ? ` · ${fmtPct((Number(lead[main.key]) || 0) / leadTotal)}` : ''}</div></div>
      )}
    </div>
  );
};

/** Result table: click a header to sort; the main numeric column carries an inline magnitude bar. */
const ResultTable: React.FC<{ result: ReportResult }> = ({ result }) => {
  const [sort, setSort] = useState<{ key: string; dir: 1 | -1 } | null>(null);
  useEffect(() => setSort(null), [result.runId]);
  const main = result.columns.find(c => c.format === 'number' || c.format === 'count');
  const rows = useMemo(() => {
    if (!sort) return result.rows;
    return [...result.rows].sort((a, b) => {
      const x = a[sort.key], y = b[sort.key];
      const nx = Number(x), ny = Number(y);
      const c = !Number.isNaN(nx) && !Number.isNaN(ny) && x !== '' && y !== '' ? nx - ny : String(x ?? '').localeCompare(String(y ?? ''));
      return c * sort.dir;
    });
  }, [result.rows, sort]);
  const max = main ? Math.max(1, ...result.rows.map(r => Number(r[main.key]) || 0)) : 1;
  const num = (c: ReportColumn) => c.format !== 'text' && c.format !== 'time';
  return (
    <table className="src-table" style={{ fontSize: 13 }}>
      <thead><tr>{result.columns.map(c => (
        <th key={c.key} onClick={() => setSort(s => (s?.key === c.key ? { key: c.key, dir: (s.dir * -1) as 1 | -1 } : { key: c.key, dir: num(c) ? -1 : 1 }))}
            style={{ textAlign: num(c) ? 'right' : 'left', cursor: 'pointer', userSelect: 'none', whiteSpace: 'nowrap' }}>
          {c.label}{sort?.key === c.key ? (sort.dir === 1 ? ' ↑' : ' ↓') : ''}</th>
      ))}</tr></thead>
      <tbody>{rows.slice(0, 500).map((r, i) => (
        <tr key={i}>{result.columns.map(c => (
          <td key={c.key} className={num(c) ? 'mono' : ''} style={{ textAlign: num(c) ? 'right' : 'left', position: 'relative' }}>
            {main && c.key === main.key && (
              <span aria-hidden="true" style={{ position: 'absolute', right: 0, top: 6, bottom: 6, width: `${(55 * (Number(r[c.key]) || 0)) / max}%`,
                background: 'color-mix(in srgb, var(--c1) 14%, transparent)', borderRadius: 3 }} />
            )}
            <span style={{ position: 'relative' }}>{fmt(r[c.key], c)}</span>
          </td>
        ))}</tr>
      ))}</tbody>
    </table>
  );
};

export const ReportsPage: React.FC = () => {
  const { addToast } = useToast();
  const [defs, setDefs] = useState<ReportDef[]>([]);
  const [sel, setSel] = useState<ReportDef | null>(null);
  const [params, setParams] = useState<Record<string, unknown>>({});
  const [dims, setDims] = useState<string[]>(['brand']);
  const [meas, setMeas] = useState<string[]>(['subscribers', 'nrCapable']);
  const [result, setResult] = useState<ReportResult | null>(null);
  const [running, setRunning] = useState(false);
  const [tab, setTab] = useState<'run' | 'history' | 'schedules'>('run');
  const [runs, setRuns] = useState<ReportRun[]>([]);
  const [schedules, setSchedules] = useState<ReportSchedule[]>([]);
  const [every, setEvery] = useState('WEEKLY');
  const [atHour, setAtHour] = useState(6);
  const [webhook, setWebhook] = useState('');

  useEffect(() => {
    reportsApi.catalog().then(d => { setDefs(d); setSel(d.find(x => x.id === 'device-landscape') || d[0]); }).catch(() => undefined);
  }, []);
  useEffect(() => {
    if (!sel) return;
    const p: Record<string, unknown> = {};
    sel.params.forEach(x => { if (x.defaultValue !== null && x.defaultValue !== undefined) p[x.key] = x.defaultValue; });
    setParams(p);
    setResult(null);
  }, [sel]);
  useEffect(() => {
    if (tab === 'history') reportsApi.runs().then(setRuns).catch(() => undefined);
    if (tab === 'schedules') reportsApi.schedules().then(setSchedules).catch(() => undefined);
  }, [tab]);

  const byCat = useMemo(() => {
    const m = new Map<string, ReportDef[]>();
    defs.forEach(d => m.set(d.category, [...(m.get(d.category) || []), d]));
    return Array.from(m.entries());
  }, [defs]);

  const body = () => (sel?.id === 'custom' ? { dimensions: dims, measures: meas, params } : { params });

  const run = async () => {
    if (!sel) return;
    setRunning(true);
    try {
      const r = await reportsApi.run(sel.id, body());
      if (!r.rows) throw new Error((r as unknown as { detail?: string }).detail || 'report failed');
      setResult(r);
    } catch (e) {
      addToast({ type: 'error', title: 'Report failed', message: String((e as Error).message) });
    } finally {
      setRunning(false);
    }
  };

  const addSchedule = async () => {
    if (!sel) return;
    const payload = sel.id === 'custom' ? { dimensions: dims, measures: meas, params } : params;
    await reportsApi.schedule({ reportId: sel.id, name: sel.title, params: payload, every, atHour, webhookUrl: webhook || undefined });
    addToast({ type: 'success', title: 'Schedule saved', message: `${sel.title} · ${every.toLowerCase()} at ${String(atHour).padStart(2, '0')}:00` });
    setTab('schedules');
  };

  const toggle = (list: string[], v: string, set: (x: string[]) => void, max: number) =>
    set(list.includes(v) ? list.filter(x => x !== v) : list.length < max ? [...list, v] : list);

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: 'Insights' }, { label: 'Reports' }]}
        title="Reports"
        subtitle="Market, network, fraud and operations reports from the analytics store. Run now, download, or schedule."
      />
      <div style={{ display: 'flex', gap: 6, margin: '14px 0' }}>
        {(['run', 'history', 'schedules'] as const).map(t => (
          <button key={t} className={`btn sm ${tab === t ? 'pri' : ''}`} onClick={() => setTab(t)}>
            {t === 'run' ? 'Run a report' : t === 'history' ? 'History' : 'Schedules'}
          </button>
        ))}
      </div>

      {tab === 'run' && (
        <div style={{ display: 'grid', gridTemplateColumns: 'minmax(220px, 280px) minmax(0, 1fr)', gap: 16 }}>
          <div className="panel" style={{ padding: 12, alignSelf: 'start' }}>
            {byCat.map(([cat, list]) => (
              <div key={cat} style={{ marginBottom: 10 }}>
                <div className="eyebrow" style={{ margin: '6px 6px' }}>{cat}</div>
                {list.map(d => (
                  <button key={d.id} onClick={() => setSel(d)} className={`nv ${sel?.id === d.id ? 'active' : ''}`}
                    style={{ width: '100%', textAlign: 'left', background: 'none', border: 0, cursor: 'pointer' }}>{d.title}</button>
                ))}
              </div>
            ))}
          </div>

          <div style={{ minWidth: 0 }}>
            {sel && (
              <div className="panel" style={{ padding: '16px 20px' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
                  <div style={{ minWidth: 0 }}>
                    <h2 style={{ margin: 0, fontSize: 18 }}>{sel.title}</h2>
                    <div style={{ color: 'var(--mut)', fontSize: 13, marginTop: 4, maxWidth: '70ch' }}>{sel.description}</div>
                    <div style={{ color: 'var(--faint)', fontSize: 12, marginTop: 4 }}>For: {sel.audience}</div>
                  </div>
                  <button className="btn pri" onClick={run} disabled={running}>{running ? 'Running…' : 'Run report'}</button>
                </div>

                {sel.id === 'custom' && (
                  <div style={{ marginTop: 14, display: 'grid', gap: 10 }}>
                    <div>
                      <div className="eyebrow">Group by (up to 4)</div>
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginTop: 6 }}>
                        {(sel.dimensions || []).map(d => (
                          <button key={d} className={`chip ${dims.includes(d) ? 'acc' : ''}`} onClick={() => toggle(dims, d, setDims, 4)}>{d}</button>
                        ))}
                      </div>
                    </div>
                    <div>
                      <div className="eyebrow">Measures (first one sorts)</div>
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginTop: 6 }}>
                        {Object.entries(sel.measures || {}).map(([k, label]) => (
                          <button key={k} className={`chip ${meas.includes(k) ? 'acc' : ''}`} onClick={() => toggle(meas, k, setMeas, 8)}>{label}</button>
                        ))}
                      </div>
                    </div>
                  </div>
                )}

                <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginTop: 14 }}>
                  {sel.params.map(p => (
                    <div key={p.key} className="form-group" style={{ minWidth: 150 }}>
                      <label>{p.label}</label>
                      {p.type.startsWith('select:') ? (
                        <select className="input-text" value={String(params[p.key] ?? '')} onChange={e => setParams({ ...params, [p.key]: e.target.value || undefined })}>
                          <option value="">All</option>
                          {p.type.slice(7).split(',').map(o => <option key={o} value={o}>{o}</option>)}
                        </select>
                      ) : (
                        <input className="input-text mono" type={p.type === 'number' ? 'number' : 'text'} value={String(params[p.key] ?? '')}
                          placeholder={p.type === 'number' ? '' : 'All'}
                          onChange={e => setParams({ ...params, [p.key]: p.type === 'number' ? Number(e.target.value) : e.target.value || undefined })} />
                      )}
                    </div>
                  ))}
                </div>

                <details style={{ marginTop: 12 }}>
                  <summary style={{ cursor: 'pointer', color: 'var(--mut)', fontSize: 13 }}>Schedule this report</summary>
                  <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'end', marginTop: 10 }}>
                    <div className="form-group"><label>Every</label>
                      <select className="input-text" value={every} onChange={e => setEvery(e.target.value)}>
                        <option value="DAILY">Day</option><option value="WEEKLY">Week (Monday)</option><option value="MONTHLY">Month (1st)</option>
                      </select></div>
                    <div className="form-group"><label>At hour</label>
                      <input className="input-text mono" type="number" min={0} max={23} value={atHour} onChange={e => setAtHour(Number(e.target.value))} /></div>
                    <div className="form-group" style={{ minWidth: 280 }}><label>Deliver CSV to webhook (optional)</label>
                      <input className="input-text mono" placeholder="https://bi.example/hooks/devicelens" value={webhook} onChange={e => setWebhook(e.target.value)} /></div>
                    <button className="btn" onClick={addSchedule}>Save schedule</button>
                  </div>
                </details>
              </div>
            )}

            {result && (
              <div className="panel" style={{ padding: '16px 20px', marginTop: 14 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', alignItems: 'center' }}>
                  <div style={{ fontSize: 12, color: 'var(--mut)' }}>
                    {result.rows.length.toLocaleString()} rows · {result.tookMs} ms · {result.generatedAt.replace('T', ' ').slice(0, 19)} UTC
                  </div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <button className="btn sm" onClick={() => reportsApi.open(result.runId, 'csv', `${result.reportId}-${result.runId}`)}>Download CSV</button>
                    <button className="btn sm" onClick={() => reportsApi.open(result.runId, 'html', result.reportId)}>Printable report</button>
                  </div>
                </div>
                <ResultSummary result={result} />
                <ResultChart result={result} />
                <div style={{ overflowX: 'auto', marginTop: 14 }}>
                  <ResultTable result={result} />
                  {result.rows.length === 0 && <div style={{ padding: 20, color: 'var(--mut)', textAlign: 'center' }}>No rows for these parameters.</div>}
                </div>
              </div>
            )}
          </div>
        </div>
      )}

      {tab === 'history' && (
        <div className="panel" style={{ padding: 16, overflowX: 'auto' }}>
          <table style={{ width: '100%', fontSize: 13, borderCollapse: 'collapse' }}>
            <thead><tr>{['Report', 'Started', 'Status', 'Rows', 'By', ''].map(h => <th key={h} style={{ textAlign: 'left', padding: 6 }}>{h}</th>)}</tr></thead>
            <tbody>{runs.map(r => (
              <tr key={r.id} style={{ borderTop: '1px solid var(--line)' }}>
                <td style={{ padding: 6 }}>{defs.find(d => d.id === r.reportId)?.title || r.reportId}</td>
                <td className="mono" style={{ padding: 6 }}>{String(r.startedAt).replace('T', ' ').slice(0, 19)}</td>
                <td style={{ padding: 6 }}><span className={`chip ${r.status === 'DONE' ? 'ok' : r.status === 'FAILED' ? 'bad' : ''}`}><i />{r.status}</span>{r.error ? ` ${r.error}` : ''}</td>
                <td className="mono" style={{ padding: 6 }}>{r.rowCount ?? '—'}</td>
                <td style={{ padding: 6 }}>{r.requestedBy || '—'}</td>
                <td style={{ padding: 6, whiteSpace: 'nowrap' }}>{r.status === 'DONE' && (<>
                  <button className="btn sm" onClick={() => reportsApi.open(r.id, 'csv', `${r.reportId}-${r.id}`)}>CSV</button>{' '}
                  <button className="btn sm" onClick={() => reportsApi.open(r.id, 'html', r.reportId)}>View</button></>)}</td>
              </tr>
            ))}</tbody>
          </table>
          {runs.length === 0 && <div style={{ padding: 20, color: 'var(--mut)' }}>No reports run yet.</div>}
        </div>
      )}

      {tab === 'schedules' && (
        <div className="panel" style={{ padding: 16, overflowX: 'auto' }}>
          <table style={{ width: '100%', fontSize: 13, borderCollapse: 'collapse' }}>
            <thead><tr>{['Report', 'Every', 'Next run', 'Last run', 'Delivery', ''].map(h => <th key={h} style={{ textAlign: 'left', padding: 6 }}>{h}</th>)}</tr></thead>
            <tbody>{schedules.map(s => (
              <tr key={s.id} style={{ borderTop: '1px solid var(--line)' }}>
                <td style={{ padding: 6 }}>{s.name}</td>
                <td style={{ padding: 6 }}>{s.every.toLowerCase()} at {String(s.atHour).padStart(2, '0')}:00</td>
                <td className="mono" style={{ padding: 6 }}>{String(s.nextRun).replace('T', ' ').slice(0, 16)}</td>
                <td className="mono" style={{ padding: 6 }}>{s.lastRun ? String(s.lastRun).replace('T', ' ').slice(0, 16) : '—'}</td>
                <td style={{ padding: 6 }}>{s.webhookUrl ? 'webhook (CSV, signed)' : 'kept in history'}</td>
                <td style={{ padding: 6 }}><button className="btn sm" onClick={async () => { await reportsApi.unschedule(s.id); setSchedules(schedules.filter(x => x.id !== s.id)); }}>Remove</button></td>
              </tr>
            ))}</tbody>
          </table>
          {schedules.length === 0 && <div style={{ padding: 20, color: 'var(--mut)' }}>No schedules yet. Open a report and use “Schedule this report”.</div>}
        </div>
      )}
    </div>
  );
};
