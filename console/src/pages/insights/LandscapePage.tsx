import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { Adoption, BarList, Card, Columns, Donut, Flows, Heatmap, Stat, TimeSeries, fmtN, fmtPct } from '../../components/charts/Charts';

type Row = Record<string, any>;
const pretty = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, c => c.toUpperCase());

/**
 * Device analytics: what the network's subscribers carry, how old it is, what it can do versus what it uses,
 * which brands win and lose customers, and which models are rising. Server pre-computes it every 30 s.
 */
export const LandscapePage: React.FC = () => {
  const [d, setD] = useState<Row | null>(null);
  const [err, setErr] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    const load = () => api.getDeviceAnalytics().then(x => live && setD(x)).catch(e => live && setErr(String(e.message || e)));
    load();
    const t = window.setInterval(() => { if (!document.hidden) load(); }, 30_000);
    return () => { live = false; window.clearInterval(t); };
  }, []);

  if (err && !d) return <div><PageHeader title="Device analytics" subtitle={`Analytics unavailable: ${err}`} /></div>;
  if (!d) {
    return (
      <div>
        <PageHeader title="Device analytics" subtitle="Loading…" />
        <div className="g g-4" style={{ marginTop: 18 }}>{[0, 1, 2, 3].map(i => <Skeleton key={i} height={96} />)}</div>
        <div className="g g-2" style={{ marginTop: 14 }}><Skeleton height={260} /><Skeleton height={260} /></div>
      </div>
    );
  }

  const k = d.kpis as Row;
  const subs = Math.max(1, k.subs);
  const year = new Date().getFullYear();
  const brands = (d.brands as Row[]).map(b => ({ label: b.brand, value: b.n }));
  const restBrands = subs - brands.reduce((s, b) => s + b.value, 0);
  if (restBrands > 0) brands.push({ label: 'Other', value: restBrands });   // brands beyond the top 12
  const years = (d.years as Row[]).filter(y => y.year >= year - 15);
  const older = (d.years as Row[]).filter(y => y.year < year - 15).reduce((s, y) => s + y.n, 0);
  const switching = (d.switching as Row[]).map(s => ({ from: s.fromBrand, to: s.toBrand, value: s.n }));
  const switchers = switching.filter(f => f.from !== f.to).reduce((s, f) => s + f.value, 0);
  const allChanges = switching.reduce((s, f) => s + f.value, 0);
  // net customer movement per brand (gained from other brands minus lost to them)
  const net = new Map<string, number>();
  switching.filter(f => f.from !== f.to).forEach(f => { net.set(f.to, (net.get(f.to) || 0) + f.value); net.set(f.from, (net.get(f.from) || 0) - f.value); });
  const netRows = [...net.entries()].filter(([b]) => b !== 'Unknown').sort((a, b) => b[1] - a[1]);
  const netMax = Math.max(1, ...netRows.map(r => Math.abs(r[1])));
  const kinds = (d.changeKinds as Row[]).map(x => ({ label: pretty(x.k), value: x.v }));
  const byDay = d.changesByDay as Row[];
  const top = d.topModels as Row[];
  const rising = d.rising as Row[];

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: 'Insights' }, { label: 'Device analytics' }]}
        title="Device analytics"
        subtitle={`What ${fmtN(k.subs)} active subscribers carry: brands, age, capabilities in use, switching and momentum (last 30 days).`}
        badges={<span className="chip ok"><i />Updated {new Date(d.asOf).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })}</span>}
      />

      <div className="g g-4" style={{ marginTop: 18 }}>
        <Stat label="Active devices" value={fmtN(k.subs)} note={`${fmtN(k.models)} models · ${fmtN(k.tacs)} TACs`} />
        <Stat label="5G capable" value={fmtPct(k.nrCap / subs, 0)} note={`${fmtPct(k.nrUsed / Math.max(1, k.nrCap), 0)} of them used 5G`} tone={k.nrUsed / Math.max(1, k.nrCap) < 0.5 ? 'warn' : 'ok'} />
        <Stat label="Median device year" value={String(k.medYear || '—')} note={`average age ${(year - (k.avgYear || year)).toFixed(1)} years`} />
        <Stat label="Switched brand" value={allChanges ? fmtPct(switchers / allChanges, 0) : '—'} note={`${fmtN(switchers)} of ${fmtN(allChanges)} device changes`} />
      </div>

      <div className="g g-3" style={{ marginTop: 14 }}>
        <Card title="Brand share" sub="Active subscribers by handset brand">
          <Donut data={brands} centerLabel="subscribers" />
        </Card>
        <Card title="Operating systems" sub="Share of the active base">
          <Donut data={(d.byOs as Row[]).map(x => ({ label: x.k, value: x.v }))} centerLabel="devices" />
        </Card>
        <Card title="Device types" sub="Handsets, IoT modules, routers…">
          <Donut data={(d.byType as Row[]).map(x => ({ label: pretty(x.k), value: x.v }))} centerLabel="devices" />
        </Card>
      </div>

      <div className="g g-2" style={{ marginTop: 14 }}>
        <Card title="Capability: capable vs. in use" sub="Light bar: devices that support it. Dark bar: subscribers seen using it in 30 days.">
          <Adoption total={subs} rows={[
            { label: '4G LTE', capable: k.lteCap, used: k.lteUsed },
            { label: '5G NR', capable: k.nrCap, used: k.nrUsed },
            { label: '5G on our bands', capable: k.ourNr },
            { label: 'VoLTE', capable: k.volte },
            { label: 'VoNR', capable: k.vonr },
            { label: 'eSIM', capable: k.esim },
          ]} />
        </Card>
        <Card title="Device age" sub={`Active subscribers by model release year${older ? ` (${fmtN(older)} older than ${year - 15} not shown)` : ''}`}>
          <Columns labels={years.map(y => String(y.year))} series={[
            { name: '5G capable', values: years.map(y => y.nr), color: 'var(--c3)' },
            { name: 'No 5G', values: years.map(y => y.n - y.nr), color: 'var(--c1)' },
          ]} />
        </Card>
      </div>

      <div className="sec">
        <div className="sec-h"><div><h2>Brand switching</h2><span className="sub">Every device change in the last 30 days: the brand customers left and the brand they moved to. Hover a band or a brand.</span></div></div>
        <div className="g" style={{ gridTemplateColumns: 'minmax(0, 2fr) minmax(0, 1fr)', gap: 14 }}>
          <Card title="Flows: previous → new handset brand" sub={`${fmtN(allChanges)} device changes · same-brand upgrades drawn faint`}>
            <Flows flows={switching} />
          </Card>
          <Card title="Net customers won or lost" sub="Gained from other brands minus lost to them">
            <div style={{ display: 'grid', gap: 7 }}>
              {netRows.slice(0, 10).map(([b, v]) => (
                <div key={b} style={{ display: 'grid', gridTemplateColumns: '90px 1fr 1fr 56px', alignItems: 'center', gap: 6, fontSize: 12.5 }} title={`${b}: ${v > 0 ? '+' : ''}${v.toLocaleString()}`}>
                  <span style={{ color: 'var(--fg2)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{b}</span>
                  <div style={{ display: 'flex', justifyContent: 'flex-end' }}>{v < 0 && <div style={{ width: `${(100 * -v) / netMax}%`, height: 9, borderRadius: '4px 0 0 4px', background: 'var(--c2)' }} />}</div>
                  <div>{v > 0 && <div style={{ width: `${(100 * v) / netMax}%`, height: 9, borderRadius: '0 4px 4px 0', background: 'var(--c3)' }} />}</div>
                  <span className="mono" style={{ textAlign: 'right', color: 'var(--fg2)' }}>{v > 0 ? '+' : ''}{fmtN(v)}</span>
                </div>
              ))}
            </div>
          </Card>
        </div>
      </div>

      <div className="g g-2" style={{ marginTop: 14 }}>
        <Card title="Device changes by day" sub="Upgrades, downgrades and lateral moves">
          {byDay.length > 1
            ? <TimeSeries x={byDay.map(r => r.d.slice(5))} stacked series={[
                { name: 'Upgrades', values: byDay.map(r => r.upgrades) },
                { name: 'Downgrades', values: byDay.map(r => r.downgrades) },
                { name: 'Other', values: byDay.map(r => r.other) }]} />
            : <Columns labels={byDay.map(r => r.d)} stacked series={[
                { name: 'Upgrades', values: byDay.map(r => r.upgrades) },
                { name: 'Downgrades', values: byDay.map(r => r.downgrades) },
                { name: 'Other', values: byDay.map(r => r.other) }]} />}
        </Card>
        <Card title="What kind of change" sub="Device changes classified from the old and new TAC">
          <Donut data={kinds} centerLabel="changes" />
        </Card>
      </div>

      <div className="sec">
        <div className="sec-h"><div><h2>Brands compared</h2><span className="sub">Capability mix of each brand's active devices, and how many of its users are on 5G</span></div></div>
        <Card title="Brand × capability" sub="Share of the brand's active devices · darker = higher">
          <Heatmap rows={(d.brands as Row[]).map(b => b.brand)} rowNote={(d.brands as Row[]).map(b => `${fmtN(b.n)} · ${b.year || '—'}`)}
                   cols={['4G', '5G', 'VoLTE', 'eSIM', 'Using 5G']}
                   values={(d.brands as Row[]).map(b => [b.lte, b.nr, b.volte, b.esim, b.nrUse])} />
        </Card>
      </div>

      <div className="g g-2" style={{ marginTop: 14 }}>
        <Card title="Top models" sub="Largest installed base on the network">
          <table className="src-table" style={{ fontSize: 12.5 }}>
            <thead><tr><th>#</th><th>Model</th><th style={{ textAlign: 'right' }}>Subscribers</th><th>Share</th></tr></thead>
            <tbody>{top.map((m, i) => (
              <tr key={m.mk}>
                <td className="mono" style={{ color: 'var(--faint)' }}>{i + 1}</td>
                <td><Link to={`/operate/devices/models/${encodeURIComponent(m.modelId || m.mk)}`} style={{ color: 'var(--fg)', textDecoration: 'none', fontWeight: 600 }}>{m.name}</Link>
                  <span style={{ marginLeft: 6, display: 'inline-flex', gap: 4 }}>{m.nr === 1 && <span className="chip sm ok">5G</span>}{m.year ? <span className="chip sm">{m.year}</span> : null}</span></td>
                <td className="mono" style={{ textAlign: 'right' }}>{m.n.toLocaleString()}</td>
                <td style={{ minWidth: 110 }}><div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <div style={{ flex: 1, height: 6, borderRadius: 3, background: 'var(--s3)' }}><div style={{ width: `${(100 * m.share) / Math.max(0.0001, top[0].share)}%`, height: '100%', borderRadius: 3, background: 'var(--c1)' }} /></div>
                  <span className="mono" style={{ fontSize: 11.5, color: 'var(--mut)' }}>{fmtPct(m.share)}</span></div></td>
              </tr>))}</tbody>
          </table>
        </Card>
        <Card title="Rising models" sub="New users in the last 30 days (device changes onto the model)">
          <BarList data={rising.map(m => ({ label: `${m.name}${m.nr === 1 ? ' · 5G' : ''}`, value: m.n }))} color="var(--c3)" max={10} />
        </Card>
      </div>
    </div>
  );
};
