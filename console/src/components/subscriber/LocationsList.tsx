import React from 'react';

interface LocationItem {
  region: string;
  area: string;
  share: number;
}

interface LocationsListProps {
  locations?: LocationItem[];
}

export const LocationsList: React.FC<LocationsListProps> = ({ locations = [] }) => {
  return (
    <div className="panel" style={{ padding: '16px 18px' }}>
      <h3 style={{ display: 'flex', justifyContent: 'space-between', margin: '0 0 12px' }}>
        <span>Where · 30 days</span>
        <span className="mono">{locations.length} area{locations.length === 1 ? '' : 's'}</span>
      </h3>

      <ul style={{ listStyle: 'none', margin: 0, padding: 0 }}>
        {locations.map((loc, i) => (
          <li
            key={i}
            style={{
              display: 'flex',
              justifyContent: 'space-between',
              gap: 10,
              padding: '8px 0',
              borderBottom: i < locations.length - 1 ? '1px solid var(--line)' : 0,
              fontSize: 13,
              color: 'var(--fg2)'
            }}
          >
            <span className="mono">{loc.area}</span>
            <span style={{ color: 'var(--mut)', font: '500 12px var(--m)' }}>
              {Math.round(loc.share * 100)}% of days
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
};
