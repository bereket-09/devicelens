import React, { useState, useEffect } from 'react';
import { api } from '../../api/client';
import { TrendsInsights } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Skeleton } from '../../components/common/Skeleton';
import { Card, Columns, Stat, TimeSeries, fmtN, fmtPct } from '../../components/charts/Charts';

export const TrendsPage: React.FC = () => {
  const [data, setData] = useState<TrendsInsights | null>(null);
  const [loading, setLoading] = useState(true);
  const [daysWindow, setDaysWindow] = useState(30);

  useEffect(() => {
    loadTrends(daysWindow);
  }, [daysWindow]);

  const loadTrends = async (days: number) => {
    try {
      setLoading(true);
      const res = await api.getTrends(days);
      setData(res);
    } finally {
      setLoading(false);
    }
  };

  if (loading || !data) {
    return (
      <div>
        <PageHeader title="Trends" subtitle="Calculating historical metrics..." />
        <Skeleton height={260} style={{ marginTop: 20 }} />
      </div>
    );
  }

  // Generate SVG points for device changes and upgrades
  const days = data.days;
  const x = days.map(d => d.date.slice(5));
  const sum = (k: keyof typeof days[number]) => days.reduce((a, d) => a + (Number(d[k]) || 0), 0);
  const chart = (series: { name: string; values: number[] }[], stacked = false) =>
    days.length > 1 ? <TimeSeries x={x} series={series} stacked={stacked} height={200} />
      : <Columns labels={x} stacked={false} series={series.map((s, i) => ({ ...s, color: undefined }))} height={200} />;

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: 'Insights' }, { label: 'Trends' }]}
        title="Trends"
        subtitle="How the base moves day by day: new subscribers, device upgrades and downgrades, SIM swaps and fraud."
        actions={
          <div className="switch">
            {[7, 30, 90].map(n => <button key={n} className={daysWindow === n ? 'active' : ''} onClick={() => setDaysWindow(n)}>{n} days</button>)}
          </div>
        }
      />

      <div className="g" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12, marginTop: 18 }}>
        <Stat label="New subscribers" value={fmtN(sum('newSubscribers'))} note={`last ${daysWindow} days`} />
        <Stat label="Device changes" value={fmtN(sum('deviceChanges'))} note={`${fmtN(sum('upgrades'))} upgrades · ${fmtN(sum('downgrades'))} downgrades`} />
        <Stat label="Upgrade ratio" value={sum('deviceChanges') ? fmtPct(sum('upgrades') / sum('deviceChanges'), 0) : '—'} note="of device changes were upgrades" tone="ok" />
        <Stat label="SIM swaps" value={fmtN(sum('simSwaps'))} note={`last ${daysWindow} days`} />
        <Stat label="Fraud events" value={fmtN(sum('fraudEvents'))} note="live rules" tone={sum('fraudEvents') ? 'bad' : undefined} />
      </div>

      <div className="g g-2" style={{ marginTop: 14 }}>
        <Card title="Device changes" sub="Upgrades and downgrades within all device changes, per day">
          {chart([{ name: 'Upgrades', values: days.map(d => d.upgrades) }, { name: 'Downgrades', values: days.map(d => d.downgrades) },
            { name: 'Other changes', values: days.map(d => Math.max(0, d.deviceChanges - d.upgrades - d.downgrades)) }], true)}
        </Card>
        <Card title="New subscribers" sub="First sighting on the network, per day">
          {chart([{ name: 'New subscribers', values: days.map(d => d.newSubscribers) }])}
        </Card>
        <Card title="SIM swaps" sub="Number moved to a new SIM, per day">
          {chart([{ name: 'SIM swaps', values: days.map(d => d.simSwaps) }])}
        </Card>
        <Card title="Fraud events" sub="SIM-box, SIM hopping, cloned IMEI and other fraud rules, per day">
          {chart([{ name: 'Fraud events', values: days.map(d => d.fraudEvents) }])}
        </Card>
      </div>
      {days.length <= 2 && <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 10 }}>Only {days.length} day{days.length === 1 ? '' : 's'} of history so far: the lines fill in as days pass.</div>}
    </div>
  );
};
