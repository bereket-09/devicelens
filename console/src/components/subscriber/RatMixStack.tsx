import React from 'react';
import { Rat } from '../../types/contracts';

interface RatMixStackProps {
  /** Share of active days on each radio, 0..1 (a day can use several radios, so shares do not add up to 1). */
  ratShare?: Partial<Record<Rat, number>>;
  activeDays?: number;
}

const ROWS: { rat: Rat; label: string; color: string }[] = [
  { rat: 'NR', label: '5G', color: 'var(--c3)' },
  { rat: 'EUTRAN', label: '4G LTE', color: 'var(--c1)' },
  { rat: 'UTRAN', label: '3G', color: 'var(--c4)' },
  { rat: 'GERAN', label: '2G', color: 'var(--faint)' },
];

/** Radio use over 30 days: on how many of the subscriber's active days each radio was used. */
export const RatMixStack: React.FC<RatMixStackProps> = ({ ratShare = {}, activeDays = 0 }) => (
  <div className="panel" style={{ padding: '16px 18px' }}>
    <h3 style={{ display: 'flex', justifyContent: 'space-between', margin: '0 0 12px' }}>
      <span>Radio use · 30 days</span>
      <span className="mono">{activeDays} active day{activeDays === 1 ? '' : 's'}</span>
    </h3>
    {ROWS.map(r => {
      const v = Math.max(0, Math.min(1, ratShare[r.rat] || 0));
      return (
        <div key={r.rat} style={{ marginBottom: 9 }} title={`${r.label}: used on ${Math.round(v * activeDays)} of ${activeDays} active days`}>
          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12.5, color: 'var(--fg2)', marginBottom: 4 }}>
            <span>{r.label}</span>
            <span style={{ font: '500 12px var(--m)', color: 'var(--mut)' }}>{v === 0 ? 'not used' : `${Math.round(v * 100)}% of days`}</span>
          </div>
          <div style={{ height: 6, borderRadius: 3, background: 'var(--s3)', overflow: 'hidden' }}>
            <div style={{ width: `${v * 100}%`, height: '100%', background: r.color, borderRadius: 3 }} />
          </div>
        </div>
      );
    })}
  </div>
);
