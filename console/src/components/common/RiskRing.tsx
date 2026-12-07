import React from 'react';

interface Signal {
  name: string;
  value: string;
}

interface RiskRingProps {
  score: number;
  level: 'low' | 'medium' | 'high' | 'unknown';
  signals?: Signal[];
}

export const RiskRing: React.FC<RiskRingProps> = ({ score, level, signals = [] }) => {
  const r = 36;
  const circumference = 2 * Math.PI * r;
  const strokeDash = (Math.min(100, Math.max(0, score)) / 100) * circumference;
  
  const strokeColor = level === 'unknown' ? 'var(--faint)' : level === 'low' ? 'var(--ok)' :
                      level === 'medium' ? 'var(--warn)' : 'var(--bad)';
  const labelText = level === 'unknown' ? 'NOT ASSESSED' : level === 'low' ? 'LOW RISK' :
                    level === 'medium' ? 'MEDIUM RISK' : 'HIGH RISK';

  return (
    <div
      className="panel"
      style={{
        padding: '16px 20px',
        display: 'grid',
        gridTemplateColumns: '88px minmax(0, 1fr)',
        gap: 16,
        alignItems: 'center'
      }}
    >
      <svg viewBox="0 0 88 88" width="88" height="88" role="img" aria-label={`Risk score ${score} of 100, ${level}`}>
        <circle cx="44" cy="44" r={r} fill="none" stroke="var(--s3)" strokeWidth="8" />
        <circle
          cx="44"
          cy="44"
          r={r}
          fill="none"
          stroke={strokeColor}
          strokeWidth="8"
          strokeLinecap="round"
          strokeDasharray={`${strokeDash.toFixed(1)} ${circumference.toFixed(1)}`}
          transform="rotate(-90 44 44)"
        />
        <text x="44" y="44" textAnchor="middle" fontFamily="var(--f)" fontWeight="600" fontSize="22" fill="var(--fg)">
          {score}
        </text>
        <text x="44" y="60" textAnchor="middle" fontFamily="var(--m)" fontSize="9" fill="var(--faint)">
          {labelText}
        </text>
      </svg>

      <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 6, fontSize: 12.5, color: 'var(--mut)' }}>
        {signals.map((sig, idx) => (
          <li key={idx} style={{ display: 'flex', justifyContent: 'space-between', gap: 8 }}>
            <span>{sig.name}</span>
            <b style={{ fontWeight: 500, color: 'var(--fg2)' }}>{sig.value}</b>
          </li>
        ))}
      </ul>
    </div>
  );
};
