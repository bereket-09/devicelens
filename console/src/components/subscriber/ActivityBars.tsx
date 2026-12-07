import React from 'react';

interface ActivityBarsProps {
  days: { date: string; observations: number }[];
}

export const ActivityBars: React.FC<ActivityBarsProps> = ({ days = [] }) => {
  const total = days.reduce((acc, d) => acc + d.observations, 0);
  const max = Math.max(...days.map(d => d.observations), 1);
  const firstDate = days[0]?.date ? new Date(days[0].date).toLocaleDateString('en-GB', { day: 'numeric', month: 'short' }) : '30d ago';
  const lastDate = 'Today';

  return (
    <div className="panel" style={{ padding: '16px 18px' }}>
      <h3 style={{ display: 'flex', justifyContent: 'space-between', margin: '0 0 12px' }}>
        <span>Activity · 30 days</span>
        <span className="mono">{total.toLocaleString()} obs</span>
      </h3>

      <div style={{ display: 'flex', alignItems: 'flex-end', gap: 3, height: 64 }} aria-label="Observations per day for 30 days">
        {days.map((d, i) => {
          const heightPercent = Math.max(4, (d.observations / max) * 100);
          return (
            <div
              key={i}
              style={{
                flex: 1,
                borderRadius: 2,
                height: `${heightPercent}%`,
                background: 'color-mix(in srgb, var(--acc2) 55%, transparent)',
                cursor: 'pointer',
                transition: 'background 0.2s'
              }}
              title={`${d.date}: ${d.observations} observations`}
              onMouseEnter={e => { (e.currentTarget as HTMLElement).style.background = 'var(--acc2)'; }}
              onMouseLeave={e => { (e.currentTarget as HTMLElement).style.background = 'color-mix(in srgb, var(--acc2) 55%, transparent)'; }}
            />
          );
        })}
      </div>

      <div style={{ display: 'flex', justifyContent: 'space-between', marginTop: 8, font: '500 11px var(--m)', color: 'var(--faint)' }}>
        <span>{firstDate}</span>
        <span>{lastDate}</span>
      </div>
    </div>
  );
};
