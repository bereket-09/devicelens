import React, { useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { ReadinessInsights } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { useToast } from '../../context/ToastContext';
import { Adoption, BarList, Card, Stat, fmtN, fmtPct } from '../../components/charts/Charts';

export const ReadinessPage: React.FC = () => {
  const [data, setData] = useState<ReadinessInsights | null>(null);
  const [loading, setLoading] = useState(true);
  const navigate = useNavigate();
  const { addToast } = useToast();

  useEffect(() => {
    api.getReadiness()
      .then(res => setData(res))
      .finally(() => setLoading(false));
  }, []);

  const handleCreateSegmentFromGap = (gapName: string) => {
    addToast({
      type: 'info',
      title: 'Segment Template Applied',
      message: `Configured filter rules for "${gapName}".`
    });
    navigate('/engage/segments', { state: { gapName } });
  };

  if (loading || !data) {
    return (
      <div>
        <PageHeader title="Network readiness" subtitle="Loading…" />
        <Skeleton height={200} style={{ marginTop: 20 }} />
      </div>
    );
  }

  const total = Math.max(1, data.total);
  const cap = (re: RegExp) => data.capabilities.find(c => re.test(c.capability));
  const nr = cap(/^5G NR$/i), lte = cap(/4G/i), ours = cap(/our bands/i);
  const gapCount = (id: string) => data.gaps.find(g => g.id === id)?.count ?? 0;
  const GAP_HELP: Record<string, string> = {
    'nr-ready-not-on-nr': 'Phones that support our 5G bands but never attached to 5G: plan, SIM or settings. Best upsell target.',
    'lte-on-legacy': '4G phones only seen on 2G/3G: often an old SIM or a plan without 4G.',
    'legacy-devices': 'Phones that cannot use 4G: these customers lose service when 2G/3G is switched off.',
    'nr-band-gap': '5G phones without our 5G bands: they stay on 4G even with a 5G plan.',
    'unknown-tac': 'Devices the catalog does not know yet: capabilities unknown until the TAC is added.',
  };

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: 'Insights' }, { label: 'Network readiness' }]}
        title="Network readiness"
        subtitle="What the active base's devices can do versus what subscribers actually use, and the gaps worth acting on."
        badges={<span className="chip"><i />{fmtN(data.total)} active subscribers analysed</span>}
      />

      <div className="g g-4" style={{ marginTop: 18 }}>
        <Stat label="5G capable" value={fmtPct((nr?.capable ?? 0) / total, 0)} note={`${fmtN(nr?.capable ?? 0)} devices`} />
        <Stat label="5G capable, using 5G" value={nr && nr.capable ? fmtPct(nr.used / nr.capable, 0) : '—'} note="of 5G-capable subscribers, last 30 days" tone={nr && nr.capable && nr.used / nr.capable < 0.5 ? 'warn' : 'ok'} />
        <Stat label="Ready for our 5G bands" value={fmtPct((ours?.capable ?? 0) / total, 0)} note={`${fmtN(gapCount('nr-ready-not-on-nr'))} of them not on 5G yet`} />
        <Stat label="2G/3G sunset exposure" value={fmtN(gapCount('legacy-devices'))} note="phones without 4G" tone={gapCount('legacy-devices') ? 'bad' : 'ok'} />
      </div>

      <div className="g" style={{ gridTemplateColumns: 'minmax(0, 1.3fr) minmax(0, 1fr)', gap: 14, marginTop: 14 }}>
        <Card title="Capable vs. in use" sub="Share of the active base whose device supports each capability, and how many of those use it">
          <Adoption total={total} rows={data.capabilities.map(c => ({ label: c.capability, capable: c.capable, used: c.used }))} />
          <div style={{ fontSize: 11.5, color: 'var(--mut)', marginTop: 10 }}>
            Unknown capability (device not fully described in the catalog): {data.capabilities.map(c => `${c.capability} ${fmtN(c.unknown)}`).join(' · ')}
          </div>
        </Card>
        <Card title="Where the opportunity is" sub="Subscribers in each readiness gap (a subscriber can be in more than one)">
          <BarList data={data.gaps.map(g => ({ label: g.name, value: g.count }))} total={total} color="var(--c4)" />
        </Card>
      </div>

      <div className="sec">
        <div className="sec-h"><div><h2>Opportunities</h2><span className="sub">Each gap is a ready-made audience: create a segment and target it with a campaign.</span></div></div>
        <div className="g" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))', gap: 14 }}>
          {data.gaps.map(g => (
            <div key={g.id} className="panel" style={{ padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ fontWeight: 600, color: 'var(--fg)' }}>{g.name}</div>
              <div style={{ display: 'flex', alignItems: 'baseline', gap: 8 }}>
                <span className="metric" style={{ fontSize: 26 }}>{fmtN(g.count)}</span>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>{fmtPct(g.count / total)} of the base</span>
              </div>
              <div style={{ height: 6, borderRadius: 3, background: 'var(--s3)' }}><div style={{ width: `${Math.min(100, (100 * g.count) / total)}%`, height: '100%', borderRadius: 3, background: 'var(--c4)' }} /></div>
              <div style={{ fontSize: 12.5, color: 'var(--mut)', flex: 1 }}>{GAP_HELP[g.id] || g.description}</div>
              <button className="btn" disabled={g.count === 0} onClick={() => handleCreateSegmentFromGap(g.name)}>Create segment</button>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
};
