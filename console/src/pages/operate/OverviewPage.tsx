import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { CollectorQuality, DeviceEvent, OverviewInsights } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { Adoption, Card, Columns, Donut, Spark, TimeSeries, fmtN, fmtPct } from '../../components/charts/Charts';

const pretty = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, c => c.toUpperCase());
const SEV_TONE: Record<string, string> = { CRITICAL: 'bad', HIGH: 'bad', MEDIUM: 'warn', LOW: 'acc', INFO: '' };

function ago(iso: string): string {
  const s = Math.max(0, (Date.now() - Date.parse(iso)) / 1000);
  return s < 60 ? `${Math.round(s)}s ago` : s < 3600 ? `${Math.round(s / 60)}m ago` : s < 86400 ? `${Math.round(s / 3600)}h ago` : `${Math.round(s / 86400)}d ago`;
}

/** The operator's landing view: health of the feed, what was detected today, readiness, and what needs attention. */
export const OverviewPage: React.FC = () => {
  const [data, setData] = useState<OverviewInsights | null>(null);
  const [collectors, setCollectors] = useState<CollectorQuality[]>([]);
  const [hot, setHot] = useState<DeviceEvent[]>([]);

  useEffect(() => {
    let live = true;
    const load = () => {
      api.getOverview().then(d => live && setData(d)).catch(() => undefined);
      api.getDataQuality().then(d => live && setCollectors(d.collectors || [])).catch(() => undefined);
      api.getEvents(undefined, 'HIGH', undefined, undefined, 1, 8).then(r => live && setHot(r.items || [])).catch(() => undefined);
    };
    load();
    const t = window.setInterval(() => { if (!document.hidden) load(); }, 30_000);
    return () => { live = false; window.clearInterval(t); };
  }, []);

  if (!data) {
    return (
      <div>
        <PageHeader title="Control Center" subtitle="Loading network telemetry…" />
        <div className="g g-4" style={{ marginTop: 20 }}>{[0, 1, 2, 3].map(i => <Skeleton key={i} height={128} />)}</div>
        <div className="g g-2" style={{ marginTop: 14 }}><Skeleton height={280} /><Skeleton height={280} /></div>
      </div>
    );
  }

  const hours = data.last24h || [];
  const hourLabels = hours.map(h => new Date(h.hour).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }));
  const obsH = hours.map(h => h.observations);
  const evH = hours.map(h => h.events);
  const r = data.readiness;
  const capableBase = Math.max(1, data.subscribers);
  const byAdapter = new Map<string, { rate: number; links: number; errors: number; imei: number }>();
  collectors.forEach(c => {
    const a = byAdapter.get(c.adapter) || { rate: 0, links: 0, errors: 0, imei: 0 };
    a.rate += c.ratePerSec; a.links += 1; a.errors += c.errors; a.imei = Math.max(a.imei, c.completeness.imei);
    byAdapter.set(c.adapter, a);
  });
  const reporting = (data.collectorsReporting ?? 0) > 0;

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: 'Operate' }, { label: 'Overview' }]}
        title="Control Center"
        subtitle="Live device intelligence across the network: what the signalling shows, what was detected today and what needs attention."
        badges={
          <>
            <span className={`chip ${reporting ? 'ok' : 'warn'}`}><i />{reporting ? `${data.collectorsReporting} collectors · ${data.sitesReporting ?? 1} site${(data.sitesReporting ?? 1) === 1 ? '' : 's'} reporting` : 'No collector heartbeat (5 min)'}</span>
            <span className="chip"><i />Catalog covers {fmtPct(data.catalogCoverage ?? 0)} of devices</span>
            {(data as any).asOf && <span className="chip"><i />Updated {new Date((data as any).asOf).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })}</span>}
          </>
        }
        actions={
          <>
            <Link to="/operate/live" className="btn"><span className="live" style={{ marginRight: 4 }} />Live activity</Link>
            <Link to="/operate/subscribers" className="btn pri">Find a subscriber</Link>
          </>
        }
      />

      <div className="g g-4" style={{ marginTop: 18 }}>
        <Link to="/operate/subscribers" className="panel" style={{ padding: '16px 18px', textDecoration: 'none' }}>
          <div className="eyebrow">Active subscribers · 30 d</div>
          <div className="metric" style={{ marginTop: 8 }}>{fmtN(data.subscribers)}</div>
          <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{fmtN(data.devices)} devices · {fmtN(data.models)} models</div>
        </Link>
        <Link to="/insights/data-quality" className="panel" style={{ padding: '16px 18px', textDecoration: 'none' }}>
          <div className="eyebrow">Signalling observations</div>
          <div className="metric" style={{ marginTop: 8 }}>{data.obsPerSec.toLocaleString()}<span style={{ fontSize: 14, color: 'var(--mut)', fontWeight: 500 }}> /s</span></div>
          <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{fmtN(obsH.reduce((a, b) => a + b, 0))} in the last 24 h</div>
          <div style={{ marginTop: 10 }}><Spark values={obsH} color="var(--c3)" /></div>
        </Link>
        <Link to="/operate/live" className="panel" style={{ padding: '16px 18px', textDecoration: 'none' }}>
          <div className="eyebrow">Detections today</div>
          <div className="metric" style={{ marginTop: 8 }}>{fmtN(data.eventsToday)}</div>
          <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{fmtN(data.deviceChangesToday ?? 0)} device changes · {fmtN(data.simSwapsToday ?? 0)} SIM swaps</div>
          <div style={{ marginTop: 10 }}><Spark values={evH} color="var(--c4)" /></div>
        </Link>
        <Link to="/operate/fraud" className="panel" style={{ padding: '16px 18px', textDecoration: 'none' }}>
          <div className="eyebrow">Open fraud cases</div>
          <div className="metric" style={{ marginTop: 8, color: data.openCases > 0 ? 'var(--bad)' : 'var(--fg)' }}>{fmtN(data.openCases)}</div>
          <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 4 }}>{data.openCases > 0 ? 'Review in Fraud & EIR' : 'Nothing waiting'}</div>
        </Link>
      </div>

      <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1.7fr) minmax(0, 1fr)', gap: 14, marginTop: 14 }}>
        <Card title="Signalling traffic" sub="Observations published per hour, all collectors">
          {hours.length > 1 ? <TimeSeries x={hourLabels} series={[{ name: 'Observations', values: obsH }]} height={210} />
            : <div style={{ color: 'var(--mut)', fontSize: 13, padding: '30px 0' }}>Traffic history builds up as collectors report.</div>}
        </Card>
        <Card title="What was detected today" sub="Detection events by type (live rules, shadow excluded)">
          <Donut data={data.eventsByType.map(e => ({ label: pretty(e.type), value: e.count }))} centerLabel="events today" size={160} />
        </Card>
      </div>

      <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1fr) minmax(0, 1fr)', gap: 14, marginTop: 14 }}>
        <Card title="Detections per hour" sub="Last 24 hours">
          <Columns labels={hourLabels} series={[{ name: 'Events', values: evH, color: 'var(--c4)' }]} height={170} />
        </Card>
        <Card title="Network readiness" sub="Devices that support it vs. subscribers using it">
          <Adoption total={capableBase} rows={[
            { label: '4G LTE', capable: r.lte.capable, used: r.lte.used },
            { label: '5G NR', capable: r.nr.capable, used: r.nr.used },
            { label: 'VoLTE', capable: r.volte.capable },
          ]} />
          <Link to="/insights/readiness" className="btn sm" style={{ marginTop: 12 }}>Open readiness</Link>
        </Card>
        <Card title="Data sources" sub="Live rate per adapter, last 5 minutes" right={<Link to="/insights/data-quality" className="btn sm">Details</Link>}>
          {byAdapter.size === 0 ? <div style={{ color: 'var(--mut)', fontSize: 13 }}>No collector has reported in the last 5 minutes.</div> : (
            <div style={{ display: 'grid', gap: 10 }}>
              {[...byAdapter.entries()].sort((a, b) => b[1].rate - a[1].rate).map(([ad, v]) => (
                <div key={ad} style={{ display: 'grid', gridTemplateColumns: '1fr auto', gap: 4 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13, color: 'var(--fg2)' }}>
                    <span style={{ width: 7, height: 7, borderRadius: '50%', background: v.errors > 0 ? 'var(--warn)' : 'var(--ok)' }} />
                    {ad} <span style={{ color: 'var(--faint)', fontSize: 11.5 }}>{v.links} link{v.links === 1 ? '' : 's'}</span>
                  </div>
                  <span className="mono" style={{ fontSize: 12.5, color: 'var(--fg)' }}>{v.rate.toFixed(1)}/s</span>
                  <div style={{ gridColumn: '1 / -1', fontSize: 11.5, color: 'var(--mut)' }}>IMEI in {fmtPct(v.imei, 0)} of messages{v.errors ? ` · ${v.errors} decode errors` : ''}</div>
                </div>
              ))}
            </div>
          )}
        </Card>
      </div>

      <div className="sec">
        <div className="sec-h">
          <div><h2>Needs attention</h2><span className="sub">Latest high-severity detections. Open one to see the subscriber's full history.</span></div>
          <Link to="/operate/fraud" className="btn sm">All fraud cases</Link>
        </div>
        <div className="panel tbl">
          <table className="src-table">
            <thead><tr><th>When</th><th>Detection</th><th>Subscriber</th><th>Device</th><th>Severity</th></tr></thead>
            <tbody>
              {hot.length === 0 && <tr><td colSpan={5} style={{ padding: 24, textAlign: 'center', color: 'var(--mut)' }}>No high-severity detections right now.</td></tr>}
              {hot.map(e => (
                <tr key={e.id}>
                  <td style={{ whiteSpace: 'nowrap' }} title={e.at}>{ago(e.at)}</td>
                  <td style={{ color: 'var(--fg)', fontWeight: 500 }}>{pretty(e.type)}{e.subkind ? <span style={{ color: 'var(--mut)', fontWeight: 400 }}> · {pretty(e.subkind)}</span> : ''}</td>
                  <td className="mono"><Link to={`/operate/subscribers/${encodeURIComponent(e.imsi)}`} style={{ color: 'var(--acc2)', textDecoration: 'none' }}>{e.msisdn ? `+${e.msisdn.replace('+', '')}` : e.imsi}</Link></td>
                  <td>{e.device || <span style={{ color: 'var(--faint)' }}>{e.tac ? `TAC ${e.tac}` : '—'}</span>}</td>
                  <td><span className={`chip sm ${SEV_TONE[e.severity] || ''}`}><i />{e.severity.toLowerCase()}</span></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
