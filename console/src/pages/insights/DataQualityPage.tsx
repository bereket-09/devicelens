import React, { useEffect, useState } from 'react';
import { api } from '../../api/client';
import { CollectorQuality } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { BarList, Card, Heatmap, Stat, fmtPct } from '../../components/charts/Charts';

function since(iso: string): string {
  const s = Math.max(0, (Date.now() - Date.parse(iso)) / 1000);
  return s < 60 ? `${Math.round(s)}s ago` : s < 3600 ? `${Math.round(s / 60)}m ago` : `${Math.round(s / 3600)}h ago`;
}

/** Feed health: is every link reporting, at what rate, and how complete is what it delivers (last 5 minutes). */
export const DataQualityPage: React.FC = () => {
  const [collectors, setCollectors] = useState<CollectorQuality[] | null>(null);

  useEffect(() => {
    let live = true;
    const load = () => api.getDataQuality().then(r => live && setCollectors(r.collectors || [])).catch(() => live && setCollectors(c => c || []));
    load();
    const t = window.setInterval(() => { if (!document.hidden) load(); }, 15_000);
    return () => { live = false; window.clearInterval(t); };
  }, []);

  if (!collectors) {
    return (
      <div>
        <PageHeader title="Data quality" subtitle="Loading feed health…" />
        <div className="g g-4" style={{ marginTop: 18 }}>{[0, 1, 2, 3].map(i => <Skeleton key={i} height={96} />)}</div>
      </div>
    );
  }

  const rate = collectors.reduce((a, c) => a + c.ratePerSec, 0);
  const weighted = (k: 'imsi' | 'msisdn' | 'imei') => (rate ? collectors.reduce((a, c) => a + c.completeness[k] * c.ratePerSec, 0) / rate : 0);
  const errors = collectors.reduce((a, c) => a + c.errors, 0);
  const ids = new Set(collectors.map(c => c.collectorId));
  const dedup = rate ? collectors.reduce((a, c) => a + c.dedupRatio * c.ratePerSec, 0) / rate : 0;
  const stale = collectors.filter(c => Date.now() - Date.parse(c.lastHeartbeat) > 90_000);
  const byAdapter = new Map<string, number>();
  collectors.forEach(c => byAdapter.set(c.adapter, (byAdapter.get(c.adapter) || 0) + c.ratePerSec));
  const links = [...collectors].sort((a, b) => b.ratePerSec - a.ratePerSec);

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: 'Insights' }, { label: 'Data quality' }]}
        title="Data quality"
        subtitle="Every feed link over the last 5 minutes: is it reporting, how fast, and how complete the identities it delivers are. Refreshes every 15 s."
        badges={
          <>
            <span className={`chip ${collectors.length && !stale.length ? 'ok' : 'warn'}`}><i />{ids.size} collector{ids.size === 1 ? '' : 's'} · {collectors.length} link{collectors.length === 1 ? '' : 's'} reporting</span>
            {stale.length > 0 && <span className="chip warn"><i />{stale.length} link{stale.length === 1 ? '' : 's'} silent for over 90 s</span>}
            <span className="chip"><i />{fmtPct(dedup, 0)} of messages de-duplicated at the edge</span>
          </>
        }
      />

      {collectors.length === 0 ? (
        <div className="panel empty-box" style={{ marginTop: 18 }}><h3>No feed has reported in the last 5 minutes</h3><p>Check Data sources: collector links, STP/DRA mirroring and ingest keys.</p></div>
      ) : (
        <>
          <div className="g g-4" style={{ marginTop: 18 }}>
            <Stat label="Incoming rate" value={`${rate.toFixed(1)}/s`} note={`${collectors.length} links`} />
            <Stat label="IMEI present" value={fmtPct(weighted('imei'), 0)} note="of messages carry the device identity" tone={weighted('imei') < 0.5 ? 'warn' : 'ok'} />
            <Stat label="MSISDN present" value={fmtPct(weighted('msisdn'), 0)} note="of messages that carry an IMSI" />
            <Stat label="Decode errors" value={errors.toLocaleString()} note="last 5 minutes" tone={errors ? 'bad' : 'ok'} />
          </div>

          <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1.4fr)', gap: 14, marginTop: 14 }}>
            <Card title="Rate by adapter" sub="Messages per second received">
              <BarList data={[...byAdapter.entries()].map(([label, value]) => ({ label, value }))} total={rate} format={v => `${v.toFixed(1)}/s`} />
            </Card>
            <Card title="Identity completeness by link" sub="Share of messages carrying each identifier · darker = more complete">
              <Heatmap rows={links.map(c => `${c.adapter} · ${c.link}`)} cols={['IMSI', 'MSISDN', 'IMEI', 'De-dup']}
                       values={links.map(c => [c.completeness.imsi, c.completeness.msisdn, c.completeness.imei, c.dedupRatio])} />
            </Card>
          </div>

          <div className="sec">
            <div className="sec-h"><div><h2>Links</h2><span className="sub">One row per collector link</span></div></div>
            <div className="panel tbl">
              <table className="src-table">
                <thead><tr><th>Link</th><th>Adapter</th><th style={{ textAlign: 'right' }}>Rate</th><th style={{ textAlign: 'right' }}>IMSI</th><th style={{ textAlign: 'right' }}>MSISDN</th><th style={{ textAlign: 'right' }}>IMEI</th><th style={{ textAlign: 'right' }}>De-duplicated</th><th style={{ textAlign: 'right' }}>Errors</th><th>Last report</th></tr></thead>
                <tbody>{links.map(c => {
                  const silent = Date.now() - Date.parse(c.lastHeartbeat) > 90_000;
                  return (
                    <tr key={`${c.collectorId}|${c.adapter}|${c.link}`}>
                      <td><b className="mono" style={{ color: 'var(--fg)' }}>{c.link}</b><div style={{ fontSize: 11, color: 'var(--faint)' }}>{c.collectorId}</div></td>
                      <td><span className="chip sm">{c.adapter}</span></td>
                      <td className="mono" style={{ textAlign: 'right' }}>{c.ratePerSec.toFixed(1)}/s</td>
                      <td className="mono" style={{ textAlign: 'right' }}>{fmtPct(c.completeness.imsi, 0)}</td>
                      <td className="mono" style={{ textAlign: 'right' }}>{fmtPct(c.completeness.msisdn, 0)}</td>
                      <td className="mono" style={{ textAlign: 'right' }}>{fmtPct(c.completeness.imei, 0)}</td>
                      <td className="mono" style={{ textAlign: 'right' }}>{fmtPct(c.dedupRatio, 0)}</td>
                      <td className="mono" style={{ textAlign: 'right', color: c.errors ? 'var(--bad)' : undefined }}>{c.errors}</td>
                      <td><span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}><span className="live" style={silent ? { background: 'var(--warn)' } : undefined} />{since(c.lastHeartbeat)}</span></td>
                    </tr>
                  );
                })}</tbody>
              </table>
            </div>
          </div>
        </>
      )}
    </div>
  );
};
